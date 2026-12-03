#include <android/multinetwork.h>

#include <errno.h>
#include <inttypes.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

int main(int argc, char **argv) {
    if (argc < 3) {
        fprintf(stderr, "Usage: network-launcher <network-handle-or-zero> <server-path> [server-args...]\n");
        return 64;
    }

    errno = 0;
    char *end = NULL;
    const unsigned long long parsed_handle = strtoull(argv[1], &end, 10);
    if (errno != 0 || end == argv[1] || *end != '\0') {
        fprintf(stderr, "Invalid Android network handle\n");
        return 65;
    }

    if (parsed_handle != 0ULL) {
        const net_handle_t network = (net_handle_t) parsed_handle;
        if (android_setprocnetwork(network) != 0) {
            fprintf(stderr, "android_setprocnetwork failed (errno=%d)\n", errno);
            return 70;
        }
    }

    execv(argv[2], &argv[2]);
    fprintf(stderr, "Could not execute Telegram Bot API server (errno=%d)\n", errno);
    return 71;
}
