// SPDX-License-Identifier: GPL-2.0-or-later
// doomgeneric on the bare RV32IM chip. The WAD sits in RAM above the stack.
#include <errno.h>
#include <string.h>
#include <strings.h>
#include <sys/stat.h>
#include <sys/types.h>
#include "doomgeneric.h"
#include "doomkeys.h"

#define IO(a) (*(volatile uint32_t *)(a))
#define LOG_LENGTH IO(0xbffe0)
#define LOG_ADDRESS IO(0xbffe4)
#define YIELD IO(0xbffe8)
#define MILLIS IO(0xbffec)
#define KEYS_LOW IO(0xbfff0)
#define KEYS_HIGH IO(0xbfff4)
#define FRAMES IO(0xbffdc)
#define FRAMEBUFFER ((volatile uint32_t *)0xc0000)
#define WAD ((const char *)0x1800000)
#define HEAP_LIMIT ((char *)0x17e0000) // leaves 128 KiB of stack

static char log_buffer[1 << 14];

// The WAD header gives the directory's size and place, and the directory ends the file.
#define WAD_LENGTH (((const uint32_t *)WAD)[2] + ((const uint32_t *)WAD)[1] * 16)

static int wad_position[8];
static int wad_used[8];

int _open(const char *path, int flags, int mode) {
    size_t n = strlen(path);
    if ((flags & 3) == 0 && n >= 9 && !strcasecmp(path + n - 9, "doom1.wad")) {
        for (int i = 0; i < 8; i++) {
            if (!wad_used[i]) {
                wad_used[i] = 1;
                wad_position[i] = 0;
                return i + 3;
            }
        }
    }
    errno = ENOENT;
    return -1;
}

int _close(int fd) {
    if (fd >= 3 && fd < 11) wad_used[fd - 3] = 0;
    return 0;
}

int _read(int fd, char *out, int n) {
    if (fd < 3 || fd >= 11) return 0;
    int *at = &wad_position[fd - 3];
    int left = (int)WAD_LENGTH - *at;
    if (n > left) n = left > 0 ? left : 0;
    memcpy(out, WAD + *at, n);
    *at += n;
    return n;
}

off_t _lseek(int fd, off_t offset, int whence) {
    if (fd < 3 || fd >= 11) return 0;
    int base = whence == 1 ? wad_position[fd - 3] : whence == 2 ? (int)WAD_LENGTH : 0;
    return wad_position[fd - 3] = base + offset;
}

int _write(int fd, const char *data, int n) {
    if (fd > 2) return n;
    for (int i = 0; i < n; i++) log_buffer[LOG_LENGTH++ % sizeof log_buffer] = data[i];
    return n;
}

void *_sbrk(int n) {
    extern char end[];
    static char *top = end;
    if (top + n > HEAP_LIMIT) {
        errno = ENOMEM;
        return (void *)-1;
    }
    char *old = top;
    top += n;
    return old;
}

int _fstat(int fd, struct stat *s) { s->st_mode = fd < 3 ? S_IFCHR : S_IFREG; return 0; }
int _isatty(int fd) { return fd < 3; }
int _getpid(void) { return 1; }
int _kill(int pid, int signal) { errno = EINVAL; return -1; }
int _unlink(const char *path) { errno = ENOENT; return -1; }
int _link(const char *a, const char *b) { errno = EPERM; return -1; }
int mkdir(const char *path, mode_t mode) { errno = EPERM; return -1; }
void _exit(int code) { for (;;) __asm__ volatile("ecall"); }

void DG_Init(void) {}
void DG_SetWindowTitle(const char *title) {}
uint32_t DG_GetTicksMs(void) { return MILLIS; }

void DG_SleepMs(uint32_t ms) {
    uint32_t start = MILLIS;
    while (MILLIS - start < ms) YIELD = 0;
}

// 320x200 scaled to 256x192, centred on the 256x256 screen.
void DG_DrawFrame(void) {
    for (int y = 0; y < 192; y++) {
        const uint32_t *from = DG_ScreenBuffer + y * 25 / 24 * 320;
        volatile uint32_t *to = FRAMEBUFFER + (y + 32) * 256;
        for (int x = 0; x < 256; x += 4, from += 5) {
            to[x] = from[0];
            to[x + 1] = from[1];
            to[x + 2] = from[2];
            to[x + 3] = from[3];
        }
    }
    FRAMES++;
}

// Bits follow the mod's Keys class. Backspace opens the menu, as there is no Escape key.
static unsigned char doom_key(int bit) {
    if (bit < 26) return 'a' + bit;
    if (bit < 36) return '0' + bit - 26;
    static const unsigned char rest[] = {KEY_USE, KEY_ENTER, KEY_ESCAPE, KEY_UPARROW, KEY_DOWNARROW,
        KEY_LEFTARROW, KEY_RIGHTARROW, KEY_RSHIFT, KEY_FIRE, KEY_TAB, KEY_STRAFE_L, KEY_STRAFE_R, '-'};
    return rest[bit - 36];
}

int DG_GetKey(int *pressed, unsigned char *key) {
    static uint64_t seen;
    uint64_t now = (KEYS_LOW | (uint64_t)KEYS_HIGH << 32) & ((1ULL << 49) - 1);
    uint64_t changed = now ^ seen;
    if (!changed) return 0;
    int bit = __builtin_ctzll(changed);
    seen ^= 1ULL << bit;
    *pressed = now >> bit & 1;
    *key = doom_key(bit);
    return 1;
}

int main(void) {
    static char *argv[] = {"doom", "-iwad", "doom1.wad", 0};
    LOG_ADDRESS = (uint32_t)log_buffer;
    doomgeneric_Create(3, argv);
    for (;;) doomgeneric_Tick();
}
