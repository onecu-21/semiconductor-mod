// What the web programs in this directory share.
#include "sys.h"

UNUSED static const u8 router[4] = {10, 0, 0, 1};

UNUSED static int lower(int c) { return c >= 'A' && c <= 'Z' ? c + 32 : c; }
// Whether s begins with prefix, in any case.
UNUSED static int starts(const char *s, const char *prefix) {
    for (; *prefix; s++, prefix++) if (lower(*s) != lower(*prefix)) return 0;
    return 1;
}
UNUSED static const char *decimal(u32 n) {
    static char out[12];
    char *p = out + 11;
    do *--p = '0' + n % 10; while (n /= 10);
    return p;
}

// 0 if it does not fit.
UNUSED static int copy(char *to, const char *from, const char *end, long room) {
    if (end - from >= room) return 0;
    while (from < end) *to++ = *from++;
    *to = 0;
    return 1;
}

UNUSED static int octets(const char *s, u8 *out) {
    for (int i = 0; i < 4; i++) {
        u32 n = 0;
        if (*s < '0' || *s > '9') return 0;
        while (*s >= '0' && *s <= '9' && n < 256) n = n * 10 + (*s++ - '0');
        if (n > 255 || (i < 3 && *s++ != '.')) return 0;
        out[i] = n;
    }
    return !*s;
}

// Everything but plain IPv4 is a name to the router. 0 if there is no such name.
UNUSED static int lookup(const char *host, u8 *ip) {
    if (octets(host, ip)) return 1;
    if (same(host, "localhost")) { ip[0] = 127; ip[1] = ip[2] = 0; ip[3] = 1; return 1; }
    static u8 query[300], answer[512];
    static const u8 start[12] = {0x35, 5, 1, 0, 0, 1};
    for (int i = 0; i < 12; i++) query[i] = start[i];
    long at = 12, mark = at++;
    int colon = 0, dot = 0;
    for (const char *s = host; ; s++) {
        if (at > 280) return 0;
        if (*s == ':') colon = 1;
        if (*s == '.' && colon) dot = 1;
        if (!*s || *s == '.') {
            long n = at - mark - 1;
            if (n < 1 || n > 63) return 0;
            query[mark] = n;
            mark = at++;
            if (!*s) break;
        } else query[at++] = *s == ':' ? '-' : *s;
    }
    if (colon) { query[mark] = 2; query[at++] = 'v'; query[at++] = dot ? '7' : '6'; at++; }
    query[at - 1] = 0;
    query[at++] = 0; query[at++] = 1; query[at++] = 0; query[at++] = 1;
    static u8 address[16] = {2, 0, 0, 53, 10, 0, 0, 1};
    int s = call(SOCKET, 2, 2, 0, 0, 0);
    static i64 limit[2] = {5, 0};
    call(SETSOCKOPT, s, 1, 66, (long)limit, 16);
    call(CONNECT, s, (long)address, 16, 0, 0);
    for (int tries = 0; tries < 3; tries++) {
        call(WRITE, s, (long)query, at, 0, 0);
        long n = call(READ, s, (long)answer, sizeof answer, 0, 0);
        if (n < 12) continue;
        call(CLOSE, s, 0, 0, 0, 0);
        if (n < at + 16 || answer[7] == 0) return 0;
        for (int i = 0; i < 4; i++) ip[i] = answer[at + 12 + i];
        return 1;
    }
    return 0;
}

static int from; // What byte() and read_line() read.
static long have, next;
static char buffer[16384], line[8192];
UNUSED static int byte(void) {
    if (next == have) {
        have = call(READ, from, (long)buffer, sizeof buffer, 0, 0);
        next = 0;
        if (have <= 0) { have = 0; return -1; }
    }
    return (u8)buffer[next++];
}
// A line of the answer without its end. -1 if there is none.
UNUSED static long read_line(void) {
    long n = 0;
    for (int c; (c = byte()) != '\n';) {
        if (c < 0) return -1;
        if (n < (long)sizeof line - 1) line[n++] = c;
    }
    if (n && line[n - 1] == '\r') n--;
    line[n] = 0;
    return n;
}

UNUSED static void limit_wait(int s, i64 seconds) {
    i64 limit[2] = {seconds, 0};
    call(SETSOCKOPT, s, 1, 66, (long)limit, 16);
    call(SETSOCKOPT, s, 1, 67, (long)limit, 16);
}

// A connection, or -1.
UNUSED static int dial(const u8 *ip, int port) {
    u8 address[16] = {2, 0, port >> 8, port, ip[0], ip[1], ip[2], ip[3]};
    int s = call(SOCKET, 2, 1, 0, 0, 0);
    limit_wait(s, 10);
    if (call(CONNECT, s, (long)address, 16, 0, 0) >= 0) return s;
    call(CLOSE, s, 0, 0, 0, 0);
    return -1;
}

// Listens on a port of every address, or returns -1.
UNUSED static int serve_port(int port) {
    u8 address[16] = {2, 0, port >> 8, port};
    int s = call(SOCKET, 2, 1, 0, 0, 0), one = 1;
    call(SETSOCKOPT, s, 1, 2, (long)&one, 4);
    if (call(BIND, s, (long)address, 16, 0, 0) >= 0 && call(LISTEN, s, 64, 0, 0, 0) >= 0) return s;
    call(CLOSE, s, 0, 0, 0, 0);
    return -1;
}

// Text that is put together before it is sent.
struct text { long size; char data[16384]; };
UNUSED static void addn(struct text *t, const char *s, long n) {
    for (long i = 0; i < n && t->size < (long)sizeof t->data - 1; i++) t->data[t->size++] = s[i];
    t->data[t->size] = 0;
}
UNUSED static void adds(struct text *t, const char *s) { addn(t, s, len(s)); }

// The other end: pc3, or its address.
UNUSED static void peer(const u8 *ip, char *out) {
    struct text t;
    t.size = 0;
    if (ip[0] == 10 && !ip[1] && (ip[2] || ip[3] > 1)) { adds(&t, "pc"); adds(&t, decimal(ip[2] << 8 | ip[3])); }
    else for (int i = 0; i < 4; i++) { if (i) adds(&t, "."); adds(&t, decimal(ip[i])); }
    copy(out, t.data, t.data + t.size, 20);
}

UNUSED static int fork(void) { return call(FORK, 17, 0, 0, 0, 0); }
// Clears away children that ended, and returns how many did.
UNUSED static int reap(void) {
    int n = 0;
    static int info[32];
    for (;; n++) {
        info[3] = info[2] = 0;
        if (call(WAITID, 0, 0, (long)info, 5, 0) < 0 || !info[3]) return n;
    }
}
