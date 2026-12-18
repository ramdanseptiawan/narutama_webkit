#define _GNU_SOURCE

#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <poll.h>
#include <signal.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

static int fail(const char *step) {
    perror(step);
    return 1;
}

static bool owned_by(pid_t owner) {
    return prctl(PR_SET_PDEATHSIG, SIGKILL) == 0 && getppid() == owner;
}

static bool read_marker(int fd, const char *marker) {
    char buffer[512] = {0};
    size_t used = 0;
    while (used < sizeof(buffer) - 1) {
        struct pollfd input = {.fd = fd, .events = POLLIN};
        if (poll(&input, 1, 1200) != 1) return false;
        ssize_t count = read(fd, buffer + used, sizeof(buffer) - used - 1);
        if (count <= 0) return false;
        used += (size_t) count;
        if (strstr(buffer, marker)) return true;
    }
    return false;
}

static int pty_child(void) {
    struct winsize size;
    struct termios settings;
    if (!isatty(STDIN_FILENO) || tcgetpgrp(STDIN_FILENO) != getpgrp() ||
        tcgetattr(STDIN_FILENO, &settings) < 0 || ioctl(STDIN_FILENO, TIOCGWINSZ, &size) < 0) {
        return fail("child PTY");
    }
    settings.c_lflag |= ISIG | ICANON;
    settings.c_cc[VINTR] = 3;
    if (tcsetattr(STDIN_FILENO, TCSANOW, &settings) < 0) return fail("tcsetattr");
    printf("tty %dx%d\n", size.ws_row, size.ws_col);
    fflush(stdout);
    char command[16];
    if (!fgets(command, sizeof(command), stdin) ||
        ioctl(STDIN_FILENO, TIOCGWINSZ, &size) < 0) return fail("read PTY resize");

    printf("resize %dx%d\n", size.ws_row, size.ws_col);
    fflush(stdout);
    for (;;) pause();
}

static void attach_pty(const char *self, pid_t owner, int master, const char *slave_name) {
    if (!owned_by(owner) || setsid() < 0) _exit(2);
    int slave = open(slave_name, O_RDWR | O_CLOEXEC | O_NOCTTY);
    if (slave < 0 || ioctl(slave, TIOCSCTTY, 0) < 0 ||
        tcsetpgrp(slave, getpgrp()) < 0) _exit(2);
    close(master);
    for (int fd = 0; fd <= 2; fd++) {
        if (dup2(slave, fd) < 0) _exit(2);
    }
    close(slave);
    execl(self, self, "pty-child", (char *) NULL);
    _exit(2);
}

static int test_pty(const char *self) {
    int master = posix_openpt(O_RDWR | O_CLOEXEC | O_NOCTTY);
    if (master < 0) return fail("posix_openpt");
    char slave[128];
    struct winsize initial = {.ws_row = 24, .ws_col = 80};
    if (grantpt(master) < 0 || unlockpt(master) < 0 || ptsname_r(master, slave, sizeof(slave)) ||
        ioctl(master, TIOCSWINSZ, &initial) < 0) return fail("open PTY");
    pid_t owner = getpid();
    pid_t child = fork();
    if (child < 0) return fail("fork");
    if (child == 0) attach_pty(self, owner, master, slave);

    struct winsize updated = {.ws_row = 36, .ws_col = 120};
    bool started = read_marker(master, "tty 24x80");
    bool resized = started && ioctl(master, TIOCSWINSZ, &updated) == 0 &&
                   write(master, "size\n", 5) == 5 && read_marker(master, "resize 36x120");
    bool sent_interrupt = resized && write(master, "\003", 1) == 1;
    int status = 0;
    pid_t result = 0;
    if (sent_interrupt) {
        for (int retry = 0; retry < 60 && result == 0; retry++) {
            result = waitpid(child, &status, WNOHANG);
            if (result == 0) usleep(20000);
        }
    }
    bool interrupted = result == child && WIFSIGNALED(status) && WTERMSIG(status) == SIGINT;
    if (result != child) {
        kill(child, SIGKILL);
        waitpid(child, NULL, 0);
    }
    close(master);
    printf("child_terminal=%d resize=%d ctrl_c_sigint=%d\n", started, resized, interrupted);
    return started && resized && interrupted ? 0 : 1;
}

static bool transfer(int fd, char *buffer, size_t size, bool sending) {
    while (size > 0) {
        ssize_t count = sending ? write(fd, buffer, size) : read(fd, buffer, size);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) return false;
        buffer += count;
        size -= (size_t) count;
    }
    return true;
}

static int relay_pty(char **command) {
    int master = posix_openpt(O_RDWR | O_CLOEXEC | O_NOCTTY);
    if (master < 0) return fail("posix_openpt");
    char name[128];
    struct winsize initial = {.ws_row = 24, .ws_col = 80};
    if (grantpt(master) < 0 || unlockpt(master) < 0 || ptsname_r(master, name, sizeof(name)) ||
        ioctl(master, TIOCSWINSZ, &initial) < 0) return fail("open PTY");
    pid_t owner = getpid();
    pid_t child = fork();
    if (child < 0) return fail("fork");
    if (child == 0) {
        if (!owned_by(owner) || setsid() < 0) _exit(2);
        int slave = open(name, O_RDWR | O_CLOEXEC | O_NOCTTY);
        if (slave < 0 || ioctl(slave, TIOCSCTTY, 0) < 0 || tcsetpgrp(slave, getpgrp()) < 0) _exit(2);
        close(master);
        for (int fd = 0; fd <= 2; fd++) {
            if (dup2(slave, fd) < 0) _exit(2);
        }
        close(slave);
        execv(command[0], command);
        _exit(127);
    }
    struct pollfd fds[] = {{.fd = STDIN_FILENO, .events = POLLIN}, {.fd = master, .events = POLLIN}};
    char buffer[4096];
    for (;;) {
        int ready = poll(fds, 2, -1);
        if (ready < 0 && errno == EINTR) continue;
        if (ready < 0) break;
        if (fds[1].revents) {
            ssize_t count = read(master, buffer, sizeof(buffer));
            if (count <= 0 || !transfer(STDOUT_FILENO, buffer, (size_t)count, true)) break;
        }
        if (fds[0].revents) {
            unsigned char frame[5];
            if (!transfer(STDIN_FILENO, (char *)frame, 1, false)) break;
            if (frame[0] == 'D') {
                if (!transfer(STDIN_FILENO, (char *)frame + 1, 2, false)) break;
                size_t size = (size_t)frame[1] * 256 + frame[2];
                if (size > sizeof(buffer) || !transfer(STDIN_FILENO, buffer, size, false) ||
                    !transfer(master, buffer, size, true)) break;
            } else if (frame[0] == 'R') {
                if (!transfer(STDIN_FILENO, (char *)frame + 1, 4, false)) break;
                struct winsize size = {
                    .ws_row = (uint16_t)(frame[1] * 256 + frame[2]),
                    .ws_col = (uint16_t)(frame[3] * 256 + frame[4]),
                };
                if (size.ws_row == 0 || size.ws_col == 0 || ioctl(master, TIOCSWINSZ, &size) < 0) break;
            } else break;
        }
    }
    close(master);
    kill(child, SIGHUP);
    for (int i = 0; i < 40; i++) {
        if (waitpid(child, NULL, WNOHANG) == child) return 0;
        usleep(25000);
    }
    kill(child, SIGKILL);
    waitpid(child, NULL, 0);
    return 0;
}

static int listen_loopback(int family, int port) {
    struct sockaddr_in ipv4 = {
        .sin_family = AF_INET,
        .sin_port = htons((uint16_t) port),
        .sin_addr.s_addr = htonl(INADDR_LOOPBACK),
    };
    struct sockaddr_in6 ipv6 = {
        .sin6_family = AF_INET6,
        .sin6_port = htons((uint16_t) port),
        .sin6_addr = IN6ADDR_LOOPBACK_INIT,
    };
    int listener = socket(family, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (listener < 0) return fail("socket");
    struct sockaddr *address = family == AF_INET ? (struct sockaddr *) &ipv4 : (struct sockaddr *) &ipv6;
    socklen_t length = family == AF_INET ? sizeof(ipv4) : sizeof(ipv6);
    if (bind(listener, address, length) < 0) {
        if (errno != EADDRINUSE) return fail("bind");
        puts("address_in_use");
        return 3;
    }
    if (listen(listener, 4) < 0 || getsockname(listener, address, &length) < 0) return fail("listen");
    printf("port=%d\n", ntohs(family == AF_INET ? ipv4.sin_port : ipv6.sin6_port));
    fflush(stdout);
    struct pollfd events[2] = {
        {.fd = STDIN_FILENO, .events = POLLIN},
        {.fd = listener, .events = POLLIN},
    };
    for (;;) {
        int ready = poll(events, 2, 5000);
        if (ready < 0) return fail("poll");
        if (ready == 0 || events[0].revents) break;
        if (events[1].revents != POLLIN) return 1;
        int client = accept4(listener, NULL, NULL, SOCK_CLOEXEC | SOCK_NONBLOCK);
        if (client < 0) return fail("accept");
        const char reply[] = "narutama-loopback\n";
        send(client, reply, sizeof(reply) - 1, MSG_NOSIGNAL);
        close(client);
    }
    close(listener);
    return 0;
}

int main(int argc, char **argv) {
    if (argc == 2 && strcmp(argv[1], "pty-child") == 0) return pty_child();
    if (argc < 3 || !owned_by((pid_t) atoi(argv[1]))) return 2;
    const char *mode = argv[2];
    if (strcmp(mode, "exec") == 0) {
        printf("uid=%d page_size=%ld\n", getuid(), sysconf(_SC_PAGESIZE));
        return getuid() != 0 ? 0 : 1;
    }
    if (strcmp(mode, "pty") == 0) return test_pty(argv[0]);
    if (argc >= 4 && strcmp(mode, "terminal") == 0) return relay_pty(argv + 3);
    if (argc == 4 && (strcmp(mode, "listen4") == 0 || strcmp(mode, "listen6") == 0)) {
        int port = atoi(argv[3]);
        return port >= 0 && port <= 65535
            ? listen_loopback(strcmp(mode, "listen4") == 0 ? AF_INET : AF_INET6, port) : 2;
    }
    return 2;
}
