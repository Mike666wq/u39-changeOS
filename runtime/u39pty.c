#define _GNU_SOURCE
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <poll.h>
#include <pty.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

static char g_token[128];

static void reset_child_signals(void) {
    sigset_t empty;
    sigemptyset(&empty);
    sigprocmask(SIG_SETMASK, &empty, NULL);
    int sigs[] = { SIGINT, SIGQUIT, SIGTERM, SIGHUP, SIGPIPE, SIGTSTP, SIGTTIN, SIGTTOU, SIGCHLD };
    for (size_t i = 0; i < sizeof(sigs) / sizeof(sigs[0]); i++) {
        signal(sigs[i], SIG_DFL);
    }
}

static void load_token(void) {
    FILE *f = fopen("/run/u39.tok", "r");
    if (!f) return;
    if (fgets(g_token, sizeof(g_token), f)) {
        size_t n = strlen(g_token);
        while (n > 0 && (g_token[n - 1] == '\n' || g_token[n - 1] == '\r')) g_token[--n] = '\0';
    }
    fclose(f);
}

static int safe_eq(const char *a, const char *b) {
    size_t la = strlen(a), lb = strlen(b);
    if (la == 0 || la != lb) return 0;
    unsigned char diff = 0;
    for (size_t i = 0; i < la; i++) diff |= (unsigned char)(a[i] ^ b[i]);
    return diff == 0;
}

static int write_all(int fd, const void *buf, size_t len) {
    const unsigned char *p = (const unsigned char *)buf;
    while (len > 0) {
        ssize_t n = write(fd, p, len);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (n == 0) return -1;
        p += n;
        len -= (size_t)n;
    }
    return 0;
}

static int read_exact(int fd, void *buf, size_t len) {
    unsigned char *p = (unsigned char *)buf;
    while (len > 0) {
        ssize_t n = read(fd, p, len);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (n == 0) return -1;
        p += n;
        len -= (size_t)n;
    }
    return 0;
}

static int read_line(int fd, char *buf, size_t max_len, int timeout_ms) {
    size_t pos = 0;
    struct pollfd pfd = { .fd = fd, .events = POLLIN };
    while (pos + 1 < max_len) {
        int r = poll(&pfd, 1, timeout_ms);
        if (r <= 0) return -1;
        char c;
        ssize_t n = read(fd, &c, 1);
        if (n <= 0) return -1;
        if (c == '\n') {
            if (pos > 0 && buf[pos - 1] == '\r') pos--;
            buf[pos] = '\0';
            return (int)pos;
        }
        buf[pos++] = c;
    }
    buf[pos] = '\0';
    return (int)pos;
}

static void handle_exec(int cfd) {
    char *cmd = (char *)malloc(262144);
    if (!cmd) return;
    int len = read_line(cfd, cmd, 262144, 5000);
    if (len < 0) {
        free(cmd);
        return;
    }
    int pipefd[2];
    if (pipe(pipefd) != 0) {
        free(cmd);
        return;
    }
    pid_t pid = fork();
    if (pid < 0) {
        close(pipefd[0]);
        close(pipefd[1]);
        free(cmd);
        return;
    }
    if (pid == 0) {
        reset_child_signals();
        setsid();
        close(pipefd[0]);
        int devnull = open("/dev/null", O_RDONLY);
        if (devnull >= 0) {
            dup2(devnull, 0);
            if (devnull > 2) close(devnull);
        }
        dup2(pipefd[1], 1);
        dup2(pipefd[1], 2);
        if (pipefd[1] > 2) close(pipefd[1]);
        close(cfd);
        chdir("/persist/projects");
        execl("/bin/sh", "sh", "-c", cmd, (char *)NULL);
        _exit(127);
    }
    free(cmd);
    close(pipefd[1]);

    struct pollfd pfds[2];
    pfds[0].fd = pipefd[0];
    pfds[0].events = POLLIN;
    pfds[1].fd = cfd;
    pfds[1].events = POLLRDHUP | POLLHUP | POLLERR;

    char buf[8192];
    int client_gone = 0;
    for (;;) {
        int r = poll(pfds, 2, 1000);
        if (r < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (pfds[1].revents & (POLLHUP | POLLERR | POLLRDHUP)) {
            client_gone = 1;
            break;
        }
        if (pfds[0].revents & (POLLIN | POLLHUP)) {
            ssize_t n = read(pipefd[0], buf, sizeof(buf));
            if (n > 0) {
                if (write_all(cfd, buf, (size_t)n) != 0) {
                    client_gone = 1;
                    break;
                }
            } else {
                break;
            }
        }
    }
    close(pipefd[0]);
    int status = 0;
    if (client_gone) {
        kill(-pid, SIGTERM);
        usleep(200000);
        kill(-pid, SIGKILL);
    }
    waitpid(pid, &status, 0);
    if (!client_gone) {
        int code = WIFEXITED(status) ? WEXITSTATUS(status) : 128 + (WIFSIGNALED(status) ? WTERMSIG(status) : 0);
        char tail[64];
        int tn = snprintf(tail, sizeof(tail), "\n__U39_EXIT__=%d\n", code);
        write_all(cfd, tail, (size_t)tn);
    }
}

static void handle_pty(int cfd, int cols, int rows) {
    if (cols < 20) cols = 80;
    if (cols > 300) cols = 300;
    if (rows < 5) rows = 24;
    if (rows > 120) rows = 120;
    struct winsize ws = { .ws_row = (unsigned short)rows, .ws_col = (unsigned short)cols };
    int master = -1;
    pid_t pid = forkpty(&master, NULL, NULL, &ws);
    if (pid < 0) return;
    if (pid == 0) {
        reset_child_signals();
        close(cfd);
        setenv("TERM", "xterm-256color", 1);
        setenv("SHELL", "/bin/sh", 1);
        setenv("LANG", "C.UTF-8", 1);
        setenv("HOME", "/root", 1);
        setenv("PATH", "/usr/local/bin:/usr/bin:/usr/sbin:/bin:/sbin", 1);
        chdir("/persist/projects");
        execl("/bin/sh", "sh", "-l", (char *)NULL);
        _exit(127);
    }

    struct pollfd pfds[2];
    pfds[0].fd = master;
    pfds[0].events = POLLIN;
    pfds[1].fd = cfd;
    pfds[1].events = POLLIN;

    unsigned char buf[8192];
    for (;;) {
        int r = poll(pfds, 2, 1000);
        if (r < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (pfds[0].revents & (POLLIN | POLLHUP | POLLERR)) {
            ssize_t n = read(master, buf, sizeof(buf));
            if (n <= 0) break;
            if (write_all(cfd, buf, (size_t)n) != 0) break;
        }
        if (pfds[1].revents & (POLLIN | POLLHUP | POLLERR)) {
            unsigned char hdr[3];
            if (read_exact(cfd, hdr, 1) != 0) break;
            if (hdr[0] == 0x00) {
                unsigned char lb[2];
                if (read_exact(cfd, lb, 2) != 0) break;
                size_t len = ((size_t)lb[0] << 8) | lb[1];
                if (len > 4096) break;
                if (len > 0) {
                    if (read_exact(cfd, buf, len) != 0) break;
                    if (write_all(master, buf, len) != 0) break;
                }
            } else if (hdr[0] == 0x01) {
                unsigned char sz[4];
                if (read_exact(cfd, sz, 4) != 0) break;
                int nc = ((int)sz[0] << 8) | sz[1];
                int nr = ((int)sz[2] << 8) | sz[3];
                if (nc >= 20 && nc <= 300 && nr >= 5 && nr <= 120) {
                    struct winsize nws = { .ws_row = (unsigned short)nr, .ws_col = (unsigned short)nc };
                    ioctl(master, TIOCSWINSZ, &nws);
                }
            } else {
                break;
            }
        }
    }
    close(master);
    kill(-pid, SIGHUP);
    kill(pid, SIGTERM);
    for (int i = 0; i < 10; i++) {
        if (waitpid(pid, NULL, WNOHANG) == pid) return;
        usleep(50000);
    }
    kill(pid, SIGKILL);
    waitpid(pid, NULL, 0);
}

static void handle_client(int cfd) {
    char line[256];
    if (read_line(cfd, line, sizeof(line), 3000) <= 0) {
        close(cfd);
        return;
    }
    char auth[16] = {0}, tok[128] = {0}, mode[16] = {0};
    int cols = 80, rows = 24;
    int parsed = sscanf(line, "%15s %127s %15s %d %d", auth, tok, mode, &cols, &rows);
    if (parsed < 3 || strcmp(auth, "AUTH") != 0 || !safe_eq(tok, g_token)) {
        close(cfd);
        return;
    }
    if (strcmp(mode, "EXEC") == 0) {
        handle_exec(cfd);
    } else if (strcmp(mode, "PTY") == 0) {
        handle_pty(cfd, cols, rows);
    }
    close(cfd);
}

int main(void) {
    signal(SIGPIPE, SIG_IGN);
    signal(SIGCHLD, SIG_IGN);
    load_token();
    if (g_token[0] == '\0') {
        fprintf(stderr, "u39pty: missing token\n");
        return 1;
    }
    int sfd = socket(AF_INET, SOCK_STREAM, 0);
    if (sfd < 0) return 2;
    int one = 1;
    setsockopt(sfd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_port = htons(18089);
    addr.sin_addr.s_addr = htonl(INADDR_ANY);
    if (bind(sfd, (struct sockaddr *)&addr, sizeof(addr)) != 0) return 3;
    if (listen(sfd, 16) != 0) return 4;
    for (;;) {
        int cfd = accept(sfd, NULL, NULL);
        if (cfd < 0) {
            if (errno == EINTR) continue;
            break;
        }
        pid_t pid = fork();
        if (pid == 0) {
            close(sfd);
            signal(SIGCHLD, SIG_DFL);
            handle_client(cfd);
            _exit(0);
        }
        close(cfd);
    }
    close(sfd);
    return 0;
}
