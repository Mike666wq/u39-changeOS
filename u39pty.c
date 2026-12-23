#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

/*
 * u39pty - Minimal standalone ARM64 Linux PTY bridge for local.u39.containers.
 *
 * Usage:
 *   libu39pty.so <cols> <rows> <prog> [args...]
 *
 * Framed stdin protocol (matches PtyClient.java):
 *   0x00 <len_hi> <len_lo> <payload...>  : write raw bytes to PTY master
 *   0x01 <cols_hi> <cols_lo> <rows_hi> <rows_lo> : resize PTY (TIOCSWINSZ)
 *
 * Stdout:
 *   Raw PTY master byte stream (full VT100/ANSI, prompt, Tab completion, TUI).
 */

static int write_all(int fd, const uint8_t *buf, size_t len) {
    size_t off = 0;
    while (off < len) {
        ssize_t n = write(fd, buf + off, len - off);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        off += (size_t)n;
    }
    return 0;
}

static int read_exact(int fd, uint8_t *buf, size_t len) {
    size_t off = 0;
    while (off < len) {
        ssize_t n = read(fd, buf + off, len - off);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (n == 0) return 0; /* EOF */
        off += (size_t)n;
    }
    return 1;
}

int main(int argc, char **argv) {
    if (argc < 4) {
        fprintf(stderr, "usage: u39pty <cols> <rows> <prog> [args...]\n");
        return 2;
    }

    int cols = atoi(argv[1]);
    int rows = atoi(argv[2]);
    if (cols < 20 || cols > 500) cols = 80;
    if (rows < 5 || rows > 200) rows = 24;

    int master = open("/dev/ptmx", O_RDWR | O_NOCTTY | O_CLOEXEC);
    if (master < 0) {
        perror("open /dev/ptmx");
        return 3;
    }

    int unlock = 0;
    if (ioctl(master, TIOCSPTLCK, &unlock) < 0) {
        perror("TIOCSPTLCK");
        close(master);
        return 4;
    }

    unsigned int pts_num = 0;
    if (ioctl(master, TIOCGPTN, &pts_num) < 0) {
        perror("TIOCGPTN");
        close(master);
        return 5;
    }

    char slave_path[64];
    snprintf(slave_path, sizeof(slave_path), "/dev/pts/%u", pts_num);

    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_col = (unsigned short)cols;
    ws.ws_row = (unsigned short)rows;
    ioctl(master, TIOCSWINSZ, &ws);

    pid_t child = fork();
    if (child < 0) {
        perror("fork");
        close(master);
        return 6;
    }

    if (child == 0) {
        prctl(PR_SET_PDEATHSIG, SIGHUP);
        close(master);
        if (setsid() < 0) _exit(10);

        int slave = open(slave_path, O_RDWR);
        if (slave < 0) {
            perror("open slave");
            _exit(11);
        }
        ioctl(slave, TIOCSCTTY, 0);
        ioctl(slave, TIOCSWINSZ, &ws);

        struct termios tio;
        if (tcgetattr(slave, &tio) == 0) {
            tio.c_iflag |= IUTF8;
            tio.c_cc[VERASE] = 0x7f; /* DEL as Backspace for modern terminals */
            tcsetattr(slave, TCSANOW, &tio);
        }

        dup2(slave, STDIN_FILENO);
        dup2(slave, STDOUT_FILENO);
        dup2(slave, STDERR_FILENO);
        if (slave > STDERR_FILENO) close(slave);

        setenv("TERM", "xterm-256color", 1);
        char cbuf[16], rbuf[16];
        snprintf(cbuf, sizeof(cbuf), "%d", cols);
        snprintf(rbuf, sizeof(rbuf), "%d", rows);
        setenv("COLUMNS", cbuf, 1);
        setenv("LINES", rbuf, 1);

        execvp(argv[3], &argv[3]);
        perror("execvp");
        _exit(127);
    }

    /* Parent: bridge framed stdin -> master, master -> raw stdout */
    signal(SIGPIPE, SIG_IGN);

    uint8_t out_buf[8192];
    uint8_t in_buf[8192];
    int stdin_open = 1;
    int master_open = 1;

    while (master_open) {
        struct pollfd fds[2];
        int nfds = 0;
        int idx_master = -1, idx_stdin = -1;

        idx_master = nfds++;
        fds[idx_master].fd = master;
        fds[idx_master].events = POLLIN;

        if (stdin_open) {
            idx_stdin = nfds++;
            fds[idx_stdin].fd = STDIN_FILENO;
            fds[idx_stdin].events = POLLIN;
        }

        int pr = poll(fds, (nfds_t)nfds, 250);
        if (pr < 0) {
            if (errno == EINTR) continue;
            break;
        }

        if (idx_master >= 0 && (fds[idx_master].revents & (POLLIN | POLLHUP | POLLERR))) {
            ssize_t n = read(master, out_buf, sizeof(out_buf));
            if (n > 0) {
                if (write_all(STDOUT_FILENO, out_buf, (size_t)n) < 0) {
                    master_open = 0;
                }
            } else if (n == 0 || (n < 0 && errno != EINTR && errno != EAGAIN)) {
                master_open = 0;
            }
        }

        if (idx_stdin >= 0 && (fds[idx_stdin].revents & (POLLIN | POLLHUP | POLLERR))) {
            uint8_t type = 0;
            int r = read_exact(STDIN_FILENO, &type, 1);
            if (r <= 0) {
                stdin_open = 0;
                kill(-child, SIGHUP);
                kill(child, SIGHUP);
            } else if (type == 0x00) {
                uint8_t hdr[2];
                if (read_exact(STDIN_FILENO, hdr, 2) <= 0) {
                    stdin_open = 0;
                } else {
                    size_t len = ((size_t)hdr[0] << 8) | (size_t)hdr[1];
                    while (len > 0) {
                        size_t chunk = len > sizeof(in_buf) ? sizeof(in_buf) : len;
                        if (read_exact(STDIN_FILENO, in_buf, chunk) <= 0) {
                            stdin_open = 0;
                            break;
                        }
                        if (write_all(master, in_buf, chunk) < 0) {
                            master_open = 0;
                            break;
                        }
                        len -= chunk;
                    }
                }
            } else if (type == 0x01) {
                uint8_t sz[4];
                if (read_exact(STDIN_FILENO, sz, 4) <= 0) {
                    stdin_open = 0;
                } else {
                    unsigned short nc = (unsigned short)(((unsigned)sz[0] << 8) | sz[1]);
                    unsigned short nr = (unsigned short)(((unsigned)sz[2] << 8) | sz[3]);
                    if (nc >= 20 && nc <= 500 && nr >= 5 && nr <= 200) {
                        ws.ws_col = nc;
                        ws.ws_row = nr;
                        ioctl(master, TIOCSWINSZ, &ws);
                        kill(-child, SIGWINCH);
                    }
                }
            }
        }

        /* Check if child already exited and master has no more buffered data */
        int status = 0;
        pid_t wp = waitpid(child, &status, WNOHANG);
        if (wp == child) {
            /* Drain any remaining PTY output briefly */
            struct pollfd drain;
            drain.fd = master;
            drain.events = POLLIN;
            while (poll(&drain, 1, 50) > 0 && (drain.revents & POLLIN)) {
                ssize_t n = read(master, out_buf, sizeof(out_buf));
                if (n <= 0) break;
                write_all(STDOUT_FILENO, out_buf, (size_t)n);
            }
            close(master);
            return WIFEXITED(status) ? WEXITSTATUS(status) : 1;
        }
    }

    close(master);
    int status = 0;
    kill(-child, SIGHUP);
    kill(child, SIGHUP);
    if (waitpid(child, &status, 0) == child) {
        return WIFEXITED(status) ? WEXITSTATUS(status) : 1;
    }
    return 0;
}
