// Dedicated, throwaway peer for scripts/mobile-tests/peer.mjs. It lives
// only for the lifetime of the pipe. Never query, log or enumerate nodes.
#include <stdio.h>
#include <string.h>
#include "../../ios/EasyTier.h"
int main(void) {
    char config[2048];
    size_t len = 0;
    while (len + 1 < sizeof(config)) {
        int ch = getchar();
        if (ch == EOF) return 1;
        if (!ch) break;
        config[len++] = (char)ch;
    }
    config[len] = '\0';
    if (!strstr(config, "no_tun = true") || !strstr(config, "listeners = [\"tcp://127.0.0.1:") ||
        easytier_ios_run_instance(config)) return 2;
    memset(config, 0, sizeof(config));
    puts("ready");
    fflush(stdout);
    (void)getchar();
    return easytier_ios_delete_instance("codex-lan-test-peer") != 0;
}
