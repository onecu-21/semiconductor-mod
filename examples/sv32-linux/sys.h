// Linux system calls without a C library, for the small programs in this directory. Build them with ./build.sh.
typedef unsigned char u8;
typedef unsigned long u32;
typedef long long i64;
enum { OPENAT = 56, CLOSE = 57, GETDENTS64 = 61, READ = 63, WRITE = 64, EXIT = 93, SIGACTION = 134,
       SOCKET = 198, BIND = 200, LISTEN = 201, SETSOCKOPT = 208, ACCEPT = 202, CONNECT = 203,
       SEEK = 62, WAITID = 95, KILL = 129, GETPID = 172, GETPEERNAME = 205, FORK = 220, PPOLL = 414 };

#define UNUSED __attribute__((unused))

UNUSED static long call(long n, long a, long b, long c, long d, long e) {
    register long a7 __asm__("a7") = n, a0 __asm__("a0") = a, a1 __asm__("a1") = b, a2 __asm__("a2") = c,
        a3 __asm__("a3") = d, a4 __asm__("a4") = e;
    __asm__ volatile("ecall" : "+r"(a0) : "r"(a7), "r"(a1), "r"(a2), "r"(a3), "r"(a4) : "memory");
    return a0;
}

UNUSED static long len(const char *s) { long n = 0; while (s[n]) n++; return n; }
UNUSED static int same(const char *a, const char *b) { while (*a && *a == *b) a++, b++; return *a == *b; }

UNUSED static int send(int to, const char *data, long size) {
    while (size > 0) {
        long n = call(WRITE, to, (long)data, size, 0, 0);
        if (n <= 0) return -1;
        data += n; size -= n;
    }
    return 0;
}
UNUSED static int text(int to, const char *s) { return send(to, s, len(s)); }

// The compiler may call these on its own.
UNUSED void *memset(void *to, int value, unsigned long n) { for (u8 *p = to; n; n--) *p++ = value; return to; }
UNUSED void *memcpy(void *to, const void *from, unsigned long n) { u8 *p = to; for (const u8 *q = from; n; n--) *p++ = *q++; return to; }

void start(long *stack);
__attribute__((naked, used)) void _start(void) { __asm__("mv a0, sp\n andi sp, sp, -16\n call start\n"); }
