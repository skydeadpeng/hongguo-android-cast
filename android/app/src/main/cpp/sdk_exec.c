// SPDX-License-Identifier: GPL-3.0-only
// Standalone host for the digest adapter. The pinned SDK image is AArch64 code, so a 32-bit app
// process cannot map it itself; on a 64-bit kernel it starts this static arm64 program instead and
// talks to it over stdin/stdout. Same adapter, same boundaries: no network, no files, no Java.
//
// Protocol (all integers little-endian):
//   startup  host writes "HGSX"
//   'L' i32 carrier, image[SDK_IMAGE_SIZE]          -> i32 status, u16 n, detail[n]
//   'D' payload[SDK_PAYLOAD_SIZE], u32 sel, u32 sec  -> i32 status, digest[SDK_DIGEST_SIZE], u16 n, detail[n]
//   'R'                                              -> i32 status, u16 n, detail[n]
// Any other byte or a closed stdin ends the process.
#include "sdk_digest.h"

#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

static int read_full(int fd, void *buffer, size_t length)
{
    uint8_t *at = (uint8_t *)buffer;
    while (length > 0) {
        ssize_t got = read(fd, at, length);
        if (got < 0 && errno == EINTR) continue;
        if (got <= 0) return -1;
        at += got;
        length -= (size_t)got;
    }
    return 0;
}

static int write_full(int fd, const void *buffer, size_t length)
{
    const uint8_t *at = (const uint8_t *)buffer;
    while (length > 0) {
        ssize_t put = write(fd, at, length);
        if (put < 0 && errno == EINTR) continue;
        if (put <= 0) return -1;
        at += put;
        length -= (size_t)put;
    }
    return 0;
}

static uint32_t get32(const uint8_t *p) { return (uint32_t)p[0] | (uint32_t)p[1] << 8 | (uint32_t)p[2] << 16 | (uint32_t)p[3] << 24; }
static void put32(uint8_t *p, uint32_t v) { p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); p[2] = (uint8_t)(v >> 16); p[3] = (uint8_t)(v >> 24); }

static int reply(int status, const uint8_t *digest)
{
    const char *detail = sdk_core_detail();
    size_t n = detail ? strlen(detail) : 0;
    if (n > 1024) n = 1024;
    uint8_t head[4 + SDK_DIGEST_SIZE + 2];
    size_t at = 0;
    put32(head, (uint32_t)status);
    at = 4;
    if (digest) { memcpy(head + at, digest, SDK_DIGEST_SIZE); at += SDK_DIGEST_SIZE; }
    head[at++] = (uint8_t)n;
    head[at++] = (uint8_t)(n >> 8);
    if (write_full(STDOUT_FILENO, head, at) != 0) return -1;
    return n ? write_full(STDOUT_FILENO, detail, n) : 0;
}

int main(void)
{
    signal(SIGPIPE, SIG_IGN);
    int sink = open("/dev/null", O_WRONLY | O_CLOEXEC);
    if (sink >= 0) { dup2(sink, STDERR_FILENO); close(sink); }
    if (write_full(STDOUT_FILENO, "HGSX", 4) != 0) return 1;
    for (;;) {
        uint8_t op;
        if (read_full(STDIN_FILENO, &op, 1) != 0) return 0;
        if (op == 'L') {
            uint8_t carrier[4];
            if (read_full(STDIN_FILENO, carrier, 4) != 0) return 1;
            uint8_t *image = (uint8_t *)malloc(SDK_IMAGE_SIZE);
            if (!image) return 1;
            if (read_full(STDIN_FILENO, image, SDK_IMAGE_SIZE) != 0) { free(image); return 1; }
            int status = sdk_core_load(image, SDK_IMAGE_SIZE, (int)get32(carrier));
            memset(image, 0, SDK_IMAGE_SIZE);
            free(image);
            if (reply(status, NULL) != 0) return 1;
        } else if (op == 'D') {
            uint8_t request[SDK_PAYLOAD_SIZE + 8], digest[SDK_DIGEST_SIZE];
            if (read_full(STDIN_FILENO, request, sizeof request) != 0) return 1;
            memset(digest, 0, sizeof digest);
            int status = sdk_core_digest(request, get32(request + SDK_PAYLOAD_SIZE), get32(request + SDK_PAYLOAD_SIZE + 4), digest);
            if (reply(status, digest) != 0) return 1;
        } else if (op == 'R') {
            if (reply(sdk_core_ready() ? SDK_OK : SDK_E_STATE, NULL) != 0) return 1;
        } else {
            return 0;
        }
    }
}
