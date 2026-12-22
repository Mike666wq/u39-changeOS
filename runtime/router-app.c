#include <unistd.h>
#include <sys/socket.h>
#include <sys/prctl.h>
#include <stdio.h>
#include <signal.h>
#include <sys/wait.h>
#include <stdlib.h>
#include <string.h>
#include <ctype.h>

// Only a socket pair between UML and the user-mode networking process.
// Supports optional validated U39_HOSTFWDS env var:
//   comma-separated entries of "127.0.0.1:<hport>-:<gport>" or "0.0.0.0:<hport>-:<gport>"
// Always appends reserved localhost PTY control port 127.0.0.1:39489-:18089.
static int valid_fwd_entry(const char *s, size_t len) {
    if (len < 13 || len > 40) return 0;
    const char *p = s;
    const char *end = s + len;
    if (len > 10 && strncmp(p, "127.0.0.1:", 10) == 0) p += 10;
    else if (len > 8 && strncmp(p, "0.0.0.0:", 8) == 0) p += 8;
    else return 0;
    long hport = 0;
    int hdigits = 0;
    while (p < end && isdigit((unsigned char)*p)) {
        hport = hport * 10 + (*p - '0');
        hdigits++;
        p++;
    }
    if (hdigits == 0 || hdigits > 5 || hport < 1024 || hport > 65535 || hport == 39489) return 0;
    if (p + 2 > end || p[0] != '-' || p[1] != ':') return 0;
    p += 2;
    long gport = 0;
    int gdigits = 0;
    while (p < end && isdigit((unsigned char)*p)) {
        gport = gport * 10 + (*p - '0');
        gdigits++;
        p++;
    }
    if (p != end || gdigits == 0 || gdigits > 5 || gport < 1 || gport > 65535 || gport == 18089) return 0;
    return 1;
}

static void build_netdev(char *out, size_t out_sz) {
    int online = (getenv("U39_ONLINE") && getenv("U39_ONLINE")[0] == '1');
    int pos = snprintf(out, out_sz, "user,id=net0,ipv6=off,restrict=%s", online ? "off" : "on");
    const char *fwds = getenv("U39_HOSTFWDS");
    int added = 0;
    if (fwds && fwds[0]) {
        const char *cur = fwds;
        while (*cur && added < 16) {
            const char *comma = strchr(cur, ',');
            size_t len = comma ? (size_t)(comma - cur) : strlen(cur);
            if (valid_fwd_entry(cur, len)) {
                int n = snprintf(out + pos, out_sz - (size_t)pos, ",hostfwd=tcp:%.*s", (int)len, cur);
                if (n > 0 && (size_t)(pos + n) < out_sz - 64) {
                    pos += n;
                    added++;
                }
            }
            if (!comma) break;
            cur = comma + 1;
        }
    }
    if (added == 0) {
        pos += snprintf(out + pos, out_sz - (size_t)pos, ",hostfwd=tcp:127.0.0.1:39488-:18080");
    }
    snprintf(out + pos, out_sz - (size_t)pos, ",hostfwd=tcp:127.0.0.1:39489-:18089");
}

int main(int argc, char **argv) {
    if ((getuid() != 2000 && getuid() < 10000) || argc < 2) return 2;
    int sp[2], status;
    if (socketpair(AF_UNIX, SOCK_DGRAM, 0, sp)) { perror("socketpair"); return 3; }
    pid_t child = fork();
    if (child < 0) return 4;
    if (!child) {
        prctl(PR_SET_PDEATHSIG, SIGTERM);
        close(sp[0]);
        char fd[96];
        snprintf(fd, sizeof fd, "dgram,id=d0,local.type=fd,local.str=%d", sp[1]);
        char q[1024];
        snprintf(q, sizeof q, "%s/libqemu-system-aarch64.so", getenv("U39_LIB"));
        char netdev[2048];
        build_netdev(netdev, sizeof netdev);
        execl(q, "router", "-M", "none", "-nodefaults", "-display", "none",
              "-monitor", "none", "-serial", "none",
              "-netdev", netdev,
              "-netdev", fd,
              "-netdev", "hubport,id=h0,hubid=0,netdev=net0",
              "-netdev", "hubport,id=h1,hubid=0,netdev=d0", (char *)0);
        perror("router");
        _exit(5);
    }
    close(sp[1]);
    pid_t vm = fork();
    if (vm == 0) {
        prctl(PR_SET_PDEATHSIG, SIGTERM);
        char vec[96];
        snprintf(vec, sizeof vec, "vec0:transport=fd,fd=%d", sp[0]);
        char **v = calloc(argc + 1, sizeof(char *));
        for (int i = 1; i < argc; i++) v[i - 1] = argv[i];
        v[argc - 1] = vec;
        execv(v[0], v);
        perror("uml");
        _exit(6);
    }
    close(sp[0]);
    if (vm < 0) { kill(child, SIGTERM); return 7; }
    if (waitpid(vm, &status, 0) < 0) status = 1;
    kill(child, SIGTERM);
    waitpid(child, NULL, 0);
    return WIFEXITED(status) ? WEXITSTATUS(status) : 8;
}
