// The most used part of curl, for http://, and for ehttp:// and ehttps:// through the router.
#include "sys.h"

enum { CREATE = 0x241 }; // O_WRONLY | O_CREAT | O_TRUNC
static const u8 router[4] = {10, 0, 0, 1};

static int show_head, only_head, quiet, show_errors, follow, fail, verbose;
static const char *method, *output, *agent = "curl/8 (semiconductor)";
static char headers[4096], request[16384], buffer[16384], line[8192], location[2048], url[2048];
static char data[65536];
static long headers_size, data_size, request_size;
static int has_data;

static void quit(int code) { for (;;) call(EXIT, code, 0, 0, 0, 0); }
static void error(int code, const char *message, const char *detail) {
    if (!quiet || show_errors) { text(2, "curl: "); text(2, message); text(2, detail); text(2, "\n"); }
    quit(code);
}
static int lower(int c) { return c >= 'A' && c <= 'Z' ? c + 32 : c; }
// Whether s begins with prefix, in any case.
static int starts(const char *s, const char *prefix) {
    for (; *prefix; s++, prefix++) if (lower(*s) != lower(*prefix)) return 0;
    return 1;
}
static void add(char *to, long *size, long room, const char *s, long n) {
    if (*size + n > room) error(2, "too much to send", "");
    for (long i = 0; i < n; i++) to[(*size)++] = s[i];
}
static void put(const char *s) { add(request, &request_size, sizeof request, s, len(s)); }
static const char *decimal(u32 n) {
    static char out[12];
    char *p = out + 11;
    do *--p = '0' + n % 10; while (n /= 10);
    return p;
}

static void copy(char *to, const char *from, const char *end, long room) {
    if (end - from >= room) error(3, "URL too long", "");
    while (from < end) *to++ = *from++;
    *to = 0;
}

static int octets(const char *s, u8 *out) {
    for (int i = 0; i < 4; i++) {
        u32 n = 0;
        if (*s < '0' || *s > '9') return 0;
        while (*s >= '0' && *s <= '9' && n < 256) n = n * 10 + (*s++ - '0');
        if (n > 255 || (i < 3 && *s++ != '.')) return 0;
        out[i] = n;
    }
    return !*s;
}

// Everything but plain IPv4 is a name to the router.
static void lookup(const char *host, u8 *ip) {
    if (octets(host, ip)) return;
    if (same(host, "localhost")) { ip[0] = 127; ip[1] = ip[2] = 0; ip[3] = 1; return; }
    static u8 query[300] = {0x35, 5, 1, 0, 0, 1}, answer[512];
    long at = 12, mark = at++;
    int colon = 0, dot = 0;
    for (const char *s = host; ; s++) {
        if (at > 280) error(6, "Could not resolve host: ", host);
        if (*s == ':') colon = 1;
        if (*s == '.' && colon) dot = 1;
        if (!*s || *s == '.') {
            long n = at - mark - 1;
            if (n < 1 || n > 63) error(6, "Could not resolve host: ", host);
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
        if (n < at + 16 || answer[7] == 0) break;
        for (int i = 0; i < 4; i++) ip[i] = answer[at + 12 + i];
        return;
    }
    error(6, "Could not resolve host: ", host);
}

static int from;
static long have, next;
static int byte(void) {
    if (next == have) {
        have = call(READ, from, (long)buffer, sizeof buffer, 0, 0);
        next = 0;
        if (have <= 0) { have = 0; return -1; }
    }
    return (u8)buffer[next++];
}
// A line of the answer without its end. -1 if there is none.
static long read_line(void) {
    long n = 0;
    for (int c; (c = byte()) != '\n';) {
        if (c < 0) return -1;
        if (n < (long)sizeof line - 1) line[n++] = c;
    }
    if (n && line[n - 1] == '\r') n--;
    line[n] = 0;
    return n;
}
// Writes that many bytes of the answer, or all of it. Returns how many were missing.
static long pass(int to, long size) {
    while (size) {
        if (next == have) {
            if (byte() < 0) return size;
            next--;
        }
        long n = have - next;
        if (size > 0 && n > size) n = size;
        if (send(to, buffer + next, n)) error(23, "Failed writing", "");
        next += n;
        if (size > 0) size -= n;
    }
    return 0;
}

// Makes the request in url. Returns 1 to go on with location.
static int fetch(int hop) {
    const char *s = url;
    int outside = 0, port = 80;
    if (starts(s, "ehttps://")) outside = 8443, s += 9;
    else if (starts(s, "ehttp://")) outside = 8080, s += 8;
    else if (starts(s, "http://")) s += 7;
    else if (starts(s, "https://")) error(1, "https:// is not in the game; for the real internet use ehttps://", "");
    else for (const char *p = s; *p && *p != '/'; p++) if (p[0] == ':' && p[1] == '/') error(1, "Protocol not supported: ", url);
    const char *authority = s;
    while (*s && *s != '/' && *s != '?' && *s != '#') s++;
    const char *path = s, *end = s;
    while (*end && *end != '#') end++;
    static char host[256], full[300];
    copy(full, authority, path, sizeof full);
    const char *h = authority, *stop;
    if (*h == '[') { for (stop = ++h; stop < path && *stop != ']'; stop++) {} }
    else for (stop = h; stop < path && *stop != ':'; stop++) {}
    copy(host, h, stop, sizeof host);
    if (*stop == ']') stop++;
    if (stop < path && *stop == ':') {
        for (port = 0, stop++; stop < path && *stop >= '0' && *stop <= '9' && port < 65536; stop++) port = port * 10 + (*stop - '0');
        if (port < 1 || port > 65535) error(3, "bad port", "");
    }
    if (!host[0]) error(3, "URL without a host", "");

    static u8 address[16] = {2, 0};
    if (outside) { port = outside; for (int i = 0; i < 4; i++) address[4 + i] = router[i]; }
    else lookup(host, address + 4);
    address[2] = port >> 8; address[3] = port;
    from = call(SOCKET, 2, 1, 0, 0, 0);
    have = next = 0;
    if (call(CONNECT, from, (long)address, 16, 0, 0) < 0) error(7, "Failed to connect to ", outside ? "the router" : host);

    const char *verb = method ? method : only_head ? "HEAD" : has_data ? "POST" : "GET";
    request_size = 0;
    put(verb); put(" ");
    if (outside) { put("http://"); put(full); }
    if (*path != '/') put("/");
    add(request, &request_size, sizeof request, path, end - path);
    put(" HTTP/1.1\r\nHost: "); put(full); put("\r\nUser-Agent: "); put(agent); put("\r\nAccept: */*\r\nConnection: close\r\n");
    if (has_data) {
        put("Content-Length: "); put(decimal(data_size)); put("\r\n");
        int typed = 0;
        for (long i = 0; i < headers_size; i++) if ((!i || headers[i - 1] == '\n') && starts(headers + i, "content-type:")) typed = 1;
        if (!typed) put("Content-Type: application/x-www-form-urlencoded\r\n");
    }
    add(request, &request_size, sizeof request, headers, headers_size);
    put("\r\n");
    if (verbose) send(2, request, request_size);
    if (send(from, request, request_size) || (has_data && send(from, data, data_size))) error(55, "Failed sending", "");

    int to = 1, status, chunked;
    long size;
    static char head[16384];
    long head_size;
    do {
        status = 0; chunked = 0; size = -1; head_size = 0; location[0] = 0;
        if (read_line() < 0) error(52, "Empty reply from server", "");
        if (!starts(line, "HTTP/")) error(1, "Not a web server", "");
        for (const char *p = line; *p; p++) if (*p == ' ') { for (p++; *p >= '0' && *p <= '9'; p++) status = status * 10 + (*p - '0'); break; }
        for (;;) {
            long n = len(line);
            if (verbose) { text(2, line); text(2, "\n"); }
            if (head_size + n + 2 < (long)sizeof head) {
                add(head, &head_size, sizeof head, line, n);
                add(head, &head_size, sizeof head, "\r\n", 2);
            }
            if (!n) break;
            const char *v = line;
            while (*v && *v != ':') v++;
            if (*v) for (v++; *v == ' '; v++) {}
            if (starts(line, "content-length:")) { for (size = 0; *v >= '0' && *v <= '9'; v++) size = size * 10 + (*v - '0'); }
            else if (starts(line, "transfer-encoding:")) chunked = starts(v, "chunked");
            else if (starts(line, "location:")) copy(location, v, v + len(v), sizeof location);
            if (read_line() < 0) error(56, "The answer ended early", "");
        }
    } while (status >= 100 && status < 200);

    if (follow && !outside && status >= 300 && status < 400 && location[0]) {
        if (hop == 10) error(47, "Too many redirects", "");
        // As curl does: a form is only sent to the first address.
        if (status < 304 && !method) has_data = 0;
        call(CLOSE, from, 0, 0, 0, 0);
        static char base[2048];
        if (location[0] == '/' && location[1] != '/') copy(base, url, path, sizeof base);
        else if (starts(location, "http://") || starts(location, "https://")) base[0] = 0;
        else {
            const char *last = path;
            for (const char *p = path; p < end && *p != '?'; p++) if (*p == '/') last = p + 1;
            copy(base, url, last, sizeof base);
        }
        long a = len(base), b = len(location);
        if (a + b + 2 > (long)sizeof url) error(3, "URL too long", "");
        long n = 0;
        for (long i = 0; i < a; i++) url[n++] = base[i];
        if (a && base[a - 1] != '/' && location[0] != '/') url[n++] = '/';
        for (long i = 0; i < b; i++) url[n++] = location[i];
        url[n] = 0;
        return 1;
    }
    if (fail && status >= 400) error(22, "The requested URL returned error: ", decimal(status));
    if (output) {
        to = call(OPENAT, -100, (long)output, CREATE, 0644, 0);
        if (to < 0) error(23, "Cannot write ", output);
    }
    if (show_head || only_head) send(to, head, head_size);
    if (only_head || status == 204 || status == 304) return 0;
    if (chunked) {
        for (;;) {
            if (read_line() < 0) error(18, "The answer ended early", "");
            long n = 0;
            for (const char *p = line; ; p++) {
                int c = lower(*p), d = c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : -1;
                if (d < 0 || n > 0x7ffffff) break;
                n = n << 4 | d;
            }
            if (!n) return 0;
            if (pass(to, n)) error(18, "The answer ended early", "");
            read_line();
        }
    }
    if (pass(to, size) && size > 0) error(18, "The answer ended early", "");
    return 0;
}

static void add_data(const char *s) {
    if (has_data) add(data, &data_size, sizeof data, "&", 1);
    has_data = 1;
    if (*s != '@') { add(data, &data_size, sizeof data, s, len(s)); return; }
    int file = same(s + 1, "-") ? 0 : call(OPENAT, -100, (long)(s + 1), 0, 0, 0);
    if (file < 0) error(26, "Cannot read ", s + 1);
    for (long n; (n = call(READ, file, (long)buffer, sizeof buffer, 0, 0)) > 0;) add(data, &data_size, sizeof data, buffer, n);
}

void start(long *stack) {
    long count = stack[0];
    char **args = (char **)(stack + 1);
    static const char *const longs[] = {"silent", "s", "show-error", "S", "location", "L", "include", "i", "head", "I", "fail", "f",
        "verbose", "v", "remote-name", "O", "output", "o", "data", "d", "header", "H", "request", "X", "user-agent", "A", 0};
    const char *target = 0;
    int remote = 0;
    for (long i = 1; i < count; i++) {
        const char *a = args[i];
        if (*a != '-' || !a[1]) { target = a; continue; }
        const char *flags = a + 1;
        if (a[1] == '-') {
            flags = 0;
            for (int k = 0; longs[k]; k += 2) if (same(a + 2, longs[k])) flags = longs[k + 1];
            if (!flags) error(2, "unknown option ", a);
        }
        for (; *flags; flags++) {
            char f = *flags;
            if (f == 's') quiet = 1;
            else if (f == 'S') show_errors = 1;
            else if (f == 'L') follow = 1;
            else if (f == 'i') show_head = 1;
            else if (f == 'I') only_head = 1;
            else if (f == 'f') fail = 1;
            else if (f == 'v') verbose = 1;
            else if (f == 'O') remote = 1;
            else if (f == 'o' || f == 'd' || f == 'H' || f == 'X' || f == 'A') {
                const char *value = flags[1] ? flags + 1 : i + 1 < count ? args[++i] : 0;
                if (!value) error(2, "option needs a value: ", a);
                if (f == 'o') output = same(value, "-") ? 0 : value;
                else if (f == 'd') add_data(value);
                else if (f == 'X') method = value;
                else if (f == 'A') agent = value;
                else {
                    add(headers, &headers_size, sizeof headers - 2, value, len(value));
                    add(headers, &headers_size, sizeof headers, "\r\n", 2);
                }
                break;
            } else error(2, "unknown option ", a);
        }
    }
    if (!target) {
        text(2, "usage: curl [-sSLiIfvO] [-o file] [-d data] [-H header] [-X method] [-A agent] url\n");
        quit(2);
    }
    copy(url, target, target + len(target), sizeof url);
    if (remote) {
        const char *last = 0, *p = target;
        for (const char *q = p; *q; q++) if (q[0] == '/' && q[1] == '/') { p = q + 2; break; }
        for (; *p && *p != '?' && *p != '#'; p++) if (*p == '/') last = p + 1;
        static char name[256];
        if (last) copy(name, last, p, sizeof name);
        if (!name[0]) error(23, "The URL has no file name; use -o", "");
        output = name;
    }
    for (int hop = 0; fetch(hop); hop++) {}
    quit(0);
}
