// A web server for the files of one directory: serve [port] [directory]
#include "sys.h"

static char request[4096], path[4200], buffer[16384];

static const char *type(const char *name) {
    static const char *const types[] = {".html", "text/html; charset=utf-8", ".txt", "text/plain; charset=utf-8", ".css", "text/css",
        ".js", "text/javascript", ".png", "image/png", ".jpg", "image/jpeg", ".gif", "image/gif", 0};
    long n = len(name);
    for (int i = 0; types[i]; i += 2) {
        long k = len(types[i]);
        if (n >= k && same(name + n - k, types[i])) return types[i + 1];
    }
    return "application/octet-stream";
}

static void head(int to, const char *status, const char *kind) {
    text(to, "HTTP/1.1 "); text(to, status);
    text(to, "\r\nConnection: close\r\nContent-Type: "); text(to, kind); text(to, "\r\n\r\n");
}

static void name(int to, const char *s) {
    for (; *s; s++) {
        if (*s == '<') text(to, "&lt;");
        else if (*s == '&') text(to, "&amp;");
        else if (*s == '"') text(to, "&quot;");
        else send(to, s, 1);
    }
}

static void list(int to, int dir) {
    head(to, "200 OK", "text/html; charset=utf-8");
    text(to, "<h1>Files</h1>\n<ul>\n");
    long n;
    while ((n = call(GETDENTS64, dir, (long)buffer, sizeof buffer, 0, 0)) > 0) {
        for (long at = 0; at < n;) {
            char *entry = buffer + at;
            const char *file = entry + 19;
            at += *(unsigned short *)(entry + 16);
            if (file[0] == '.') continue;
            const char *slash = entry[18] == 4 ? "/" : "";
            text(to, "<li><a href=\""); name(to, file); text(to, slash);
            text(to, "\">"); name(to, file); text(to, slash); text(to, "</a></li>\n");
        }
    }
    text(to, "</ul>\n");
}

static int hex(char c) { return c >= '0' && c <= '9' ? c - '0' : (c | 32) >= 'a' && (c | 32) <= 'f' ? (c | 32) - 'a' + 10 : -1; }

static void answer(int to, const char *root) {
    long size = 0;
    for (int done = 0; !done;) {
        long n = call(READ, to, (long)request + size, sizeof request - 1 - size, 0, 0);
        if (n <= 0) return;
        size += n;
        request[size] = 0;
        for (long i = 0; i + 3 < size; i++)
            if (request[i] == '\r' && request[i + 1] == '\n' && request[i + 2] == '\r' && request[i + 3] == '\n') done = 1;
        if (size == sizeof request - 1) break;
    }
    const char *in = request;
    int only_head = 0;
    if (in[0] == 'H' && in[1] == 'E' && in[2] == 'A' && in[3] == 'D') in += 4, only_head = 1;
    else if (in[0] == 'G' && in[1] == 'E' && in[2] == 'T') in += 3;
    else { head(to, "405 Method Not Allowed", "text/plain"); text(to, "Only GET works here.\n"); return; }
    if (*in++ != ' ' || *in != '/') { head(to, "400 Bad Request", "text/plain"); return; }
    long out = len(root), start = out;
    if (out > 100) return;
    for (long i = 0; i < out; i++) path[i] = root[i];
    while (*in && *in != ' ' && *in != '?' && *in != '\r') {
        char c = *in++;
        if (c == '%' && hex(in[0]) >= 0 && hex(in[1]) >= 0) c = (char)(hex(in[0]) << 4 | hex(in[1])), in += 2;
        // Nothing hidden, and no way up.
        if (!c || (c == '.' && path[out - 1] == '/')) { head(to, "404 Not Found", "text/plain"); return; }
        path[out++] = c;
    }
    path[out] = 0;
    int listing = 0;
    int file = -1;
    if (out == start || path[out - 1] == '/') {
        const char *index = "index.html";
        for (long i = 0; i <= 10; i++) path[out + i] = index[i];
        file = call(OPENAT, -100, (long)path, 0, 0, 0);
        if (file < 0) path[out] = 0, listing = 1;
    }
    if (file < 0) file = call(OPENAT, -100, (long)path, 0, 0, 0);
    if (file < 0) { head(to, "404 Not Found", "text/plain"); text(to, "Not found.\n"); return; }
    if (listing) list(to, file);
    else {
        long n = call(READ, file, (long)buffer, sizeof buffer, 0, 0);
        if (n < 0) { head(to, "404 Not Found", "text/plain"); text(to, "Not a file.\n"); }
        else {
            head(to, "200 OK", type(path));
            while (!only_head && n > 0 && send(to, buffer, n) == 0) n = call(READ, file, (long)buffer, sizeof buffer, 0, 0);
        }
    }
    call(CLOSE, file, 0, 0, 0, 0);
}

void start(long *stack) {
    long count = stack[0];
    char **args = (char **)(stack + 1);
    u32 port = 0;
    for (const char *s = count > 1 ? args[1] : "80"; *s >= '0' && *s <= '9'; s++) port = port * 10 + (*s - '0');
    const char *root = count > 2 ? args[2] : ".";
    // A reader that leaves must not end the server: ignore SIGPIPE.
    static u32 ignore[8] = {1};
    call(SIGACTION, 13, (long)ignore, 0, 8, 0);
    int server = call(SOCKET, 2, 1, 0, 0, 0);
    static int one = 1;
    call(SETSOCKOPT, server, 1, 2, (long)&one, 4);
    static u8 address[16] = {2, 0};
    address[2] = port >> 8; address[3] = port;
    if (port == 0 || port > 65535 || call(BIND, server, (long)address, 16, 0, 0) < 0 || call(LISTEN, server, 16, 0, 0, 0) < 0) {
        text(2, "serve: cannot use that port\n");
        call(EXIT, 1, 0, 0, 0, 0);
    }
    for (;;) {
        int client = call(ACCEPT, server, 0, 0, 0, 0);
        if (client < 0) continue;
        // One reader at a time, so nobody may hold the line for long.
        static i64 limit[2] = {5, 0};
        call(SETSOCKOPT, client, 1, 66, (long)limit, 16);
        call(SETSOCKOPT, client, 1, 67, (long)limit, 16);
        answer(client, root);
        call(CLOSE, client, 0, 0, 0, 0);
    }
}
