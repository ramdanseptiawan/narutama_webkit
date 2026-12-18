#include <asm/hwcap.h>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/auxv.h>
#include <unistd.h>

static const char *required_env(const char *name) {
    const char *value = getenv(name);
    if (!value || !*value) {
        fprintf(stderr, "Narutama runtime is missing %s\n", name);
        exit(1);
    }
    return value;
}

static void pass_file(const char *path, int target) {
    int file = open(path, O_RDONLY);
    if (file < 0 || dup2(file, target) < 0) {
        perror(path);
        exit(1);
    }
    if (file != target) close(file);
}

int main(int argc, char **argv) {
    const char *command = strrchr(argv[0], '/');
    command = command ? command + 1 : argv[0];
    if (argc > 1 && (strcmp(argv[1], "update") == 0 || strcmp(argv[1], "--update-now") == 0)) {
        puts("This CLI is updated with the Narutama APK.");
        return 0;
    }

    const char *root = required_env("NARUTAMA_BUNDLED_TOOLS");
    char engine[PATH_MAX];
    if (strcmp(command, "codex") == 0) {
        if ((size_t)snprintf(engine, sizeof(engine), "%s/../agents/codex/bin/codex", root) >= sizeof(engine)) {
            return 1;
        }
        char **arguments = calloc((size_t)argc + 3, sizeof(*arguments));
        if (!arguments) return 1;
        arguments[0] = argv[0];
        arguments[1] = "-c";
        arguments[2] = "check_for_update_on_startup=false";
        for (int i = 1; i < argc; ++i) arguments[i + 2] = argv[i];
        execv(engine, arguments);
        perror(engine);
        return 1;
    }

    if (strcmp(command, "opencode") == 0) {
        if ((size_t)snprintf(engine, sizeof(engine), "%s/../agents/opencode/opencode", root) >= sizeof(engine)) {
            return 1;
        }
        char **arguments = calloc((size_t)argc + 1, sizeof(*arguments));
        if (!arguments) return 1;
        arguments[0] = argv[0];
        for (int i = 1; i < argc; ++i) arguments[i] = argv[i];
        execv(engine, arguments);
        perror(engine);
        return 1;
    }

    const int antigravity = strcmp(command, "agy") == 0;
    const char *agent_dir = antigravity ? "antigravity" : "claude";
    const char *engine_name = antigravity ? "agy.va39" : "claude";
    char libraries[PATH_MAX], loader[PATH_MAX], nsswitch[PATH_MAX];
    if ((size_t)snprintf(libraries, sizeof(libraries), "%s/../agents/glibc", root) >= sizeof(libraries) ||
        (size_t)snprintf(loader, sizeof(loader), "%s/ld-linux-aarch64.so.1", libraries) >= sizeof(loader) ||
        (size_t)snprintf(engine, sizeof(engine), "%s/../agents/%s/%s", root, agent_dir, engine_name) >= sizeof(engine) ||
        (size_t)snprintf(nsswitch, sizeof(nsswitch), "%s/../agents/glibc/nsswitch.conf", root) >= sizeof(nsswitch)) {
        fputs("Narutama agent path is too long\n", stderr);
        return 1;
    }

    // The bundled glibc uses these descriptors for resolver configuration.
    pass_file(required_env("NARUTAMA_RESOLV_CONF"), 198);
    pass_file(nsswitch, 199);
    if (antigravity) {
        if (!(getauxval(AT_HWCAP) & HWCAP_ATOMICS)) {
            fputs("Antigravity requires ARMv8.1 LSE atomics.\n", stderr);
            return 1;
        }
        setenv("GODEBUG", "netdns=cgo", 1);
    } else {
        setenv("DISABLE_AUTOUPDATER", "1", 1);
    }
    unsetenv("LD_PRELOAD");

    char **arguments = calloc((size_t)argc + 6, sizeof(*arguments));
    if (!arguments) return 1;
    arguments[0] = loader;
    arguments[1] = "--library-path";
    arguments[2] = libraries;
    arguments[3] = "--argv0";
    arguments[4] = (char *)command;
    arguments[5] = engine;
    for (int i = 1; i < argc; ++i) arguments[i + 5] = argv[i];
    execv(loader, arguments);
    perror(loader);
    return 1;
}
