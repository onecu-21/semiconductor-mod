// A small web server that is set up like nginx: nginx [-t] [-c file] [-s reload|stop]
#include "http.h"

enum { SERVERS = 8, LOCATIONS = 16, NAMES = 4, WORKERS = 32, LOG_SIZE = 65536 };

struct scope {
    const char *root, *alias, *index[NAMES], *proxy, *text;
    int autoindex, code;
};
struct location { const char *path; int exact; struct scope at; };
struct server {
    int ports[NAMES], port_count, name_count, location_count;
    const char *names[NAMES], *missing;
    struct scope at;
    struct location locations[LOCATIONS];
};
struct config {
    int server_count, foreground;
    const char *log, *pid;
    struct server servers[SERVERS];
    char text[16384];
};

static struct config configs[2], *config = &configs[0];
static const char *file = "/etc/nginx/nginx.conf";
static int again, test;

static void quit(int code) { for (;;) call(EXIT, code, 0, 0, 0, 0); }

// ---- The configuration ----

static char *at;
static int row, failed;
static const char *words[NAMES + 2];
static int count;

static int wrong(const char *what, const char *detail) {
    if (!failed) {
        text(2, "nginx: [emerg] "); text(2, what); text(2, detail); text(2, " in "); text(2, file); text(2, ":"); text(2, decimal(row)); text(2, "\n");
    }
    failed = 1;
    return 0;
}

// Reads the words up to ; { or }, and returns which it was. 0 at the end.
static char statement(void) {
    count = 0;
    for (;;) {
        while (*at == ' ' || *at == '\t' || *at == '\r' || *at == '\n' || *at == '#') {
            if (*at == '#') { while (*at && *at != '\n') at++; }
            else if (*at++ == '\n') row++;
        }
        char c = *at;
        if (!c) { if (count) wrong("unexpected end of file", ""); return 0; }
        if (c == ';' || c == '{' || c == '}') {
            *at++ = 0;
            if (c == '}' && count) wrong("missing \";\"", "");
            if (c != '}' && !count) wrong("unexpected \"", c == ';' ? ";\"" : "{\"");
            return failed ? 0 : c;
        }
        char quote = c == '"' || c == '\'' ? *at++ : 0;
        const char *word = at;
        while (*at && (quote ? *at != quote : *at != ' ' && *at != '\t' && *at != '\r' && *at != '\n' && *at != ';' && *at != '{' && *at != '}')) {
            if (*at == '\n') row++;
            at++;
        }
        if (count == NAMES + 2) { wrong("too many words after ", words[0]); return 0; }
        words[count++] = word;
        // The word ends where the next sign may be, so that is looked at before it is overwritten.
        if (quote) { if (*at) *at++ = 0; else { wrong("missing quote", ""); return 0; } }
        else if (*at == ';' || *at == '{' || *at == '}') {
            char end = *at;
            *at++ = 0;
            if (end == '}') wrong("missing \";\"", "");
            return failed ? 0 : end;
        } else if (*at) { if (*at == '\n') row++; *at++ = 0; }
    }
}

static int number(const char *s) {
    int n = 0;
    if (!*s) return -1;
    for (; *s; s++) { if (*s < '0' || *s > '9' || n > 99999) return -1; n = n * 10 + (*s - '0'); }
    return n;
}

static int one_of(const char *word, const char *const *list) {
    for (; *list; list++) if (same(word, *list)) return 1;
    return 0;
}

static int need(int n) { return count == n + 1 ? 1 : wrong("invalid number of arguments in ", words[0]); }

// What may be in http, server and location alike.
static int common(struct scope *s) {
    const char *w = words[0];
    if (same(w, "root")) { if (need(1)) s->root = words[1]; }
    else if (same(w, "autoindex")) { if (need(1)) s->autoindex = same(words[1], "on"); }
    else if (same(w, "index")) { for (int i = 0; i < NAMES; i++) s->index[i] = i + 1 < count ? words[i + 1] : 0; }
    else return 0;
    return 1;
}
static int answers(struct scope *s) {
    if (!same(words[0], "return")) return 0;
    if (count < 2 || count > 3 || (s->code = number(words[1])) < 200 || s->code > 599) return wrong("invalid return", ""), 1;
    s->text = count == 3 ? words[2] : "";
    return 1;
}

// Known to nginx, but without a use here.
static const char *const idle[] = {"worker_processes", "user", "error_log", "worker_connections", "sendfile", "tcp_nopush", "tcp_nodelay",
    "keepalive_timeout", "types_hash_max_size", "default_type", "include", "gzip", "server_tokens", "proxy_set_header", "proxy_http_version", 0};

static void read_location(struct server *s) {
    if (s->location_count == LOCATIONS) { wrong("too many locations", ""); return; }
    struct location *l = &s->locations[s->location_count++];
    l->at = s->at;
    l->at.code = 0;
    l->exact = count == 3 && same(words[1], "=");
    if (count != 2 && !l->exact) { wrong("only \"location /path\" and \"location = /path\" work here", ""); return; }
    l->path = words[count - 1];
    if (l->path[0] != '/') { wrong("a location starts with /, not ", l->path); return; }
    for (char c; (c = statement()) != '}';) {
        if (!c) { wrong("unexpected end of file", ""); return; }
        if (c == '{') { wrong("unexpected block ", words[0]); return; }
        if (common(&l->at) || answers(&l->at) || one_of(words[0], idle)) {}
        else if (same(words[0], "alias")) { if (need(1)) l->at.alias = words[1]; }
        else if (same(words[0], "proxy_pass")) {
            if (need(1)) l->at.proxy = words[1];
            if (!failed && !starts(words[1], "http://") && !starts(words[1], "ehttp://") && !starts(words[1], "ehttps://"))
                wrong("invalid URL ", words[1]);
        } else { wrong("unknown directive ", words[0]); return; }
        if (failed) return;
    }
}

static void read_server(struct config *c, const struct scope *http) {
    if (c->server_count == SERVERS) { wrong("too many servers", ""); return; }
    struct server *s = &c->servers[c->server_count++];
    s->at = *http;
    for (char e; (e = statement()) != '}';) {
        if (!e) { wrong("unexpected end of file", ""); return; }
        if (e == '{') {
            if (same(words[0], "location")) read_location(s);
            else wrong("unknown block ", words[0]);
        } else if (common(&s->at) || answers(&s->at) || one_of(words[0], idle)) {}
        else if (same(words[0], "listen")) {
            int port = count > 1 ? number(words[1]) : -1;
            if (port < 1 || port > 65535 || s->port_count == NAMES) wrong("invalid port in ", "listen");
            else s->ports[s->port_count++] = port;
        } else if (same(words[0], "server_name")) {
            for (int i = 1; i < count && s->name_count < NAMES; i++) s->names[s->name_count++] = words[i];
        } else if (same(words[0], "error_page")) {
            if (count == 3 && same(words[1], "404")) s->missing = words[2];
            else wrong("only \"error_page 404 /page\" works here", "");
        } else wrong("unknown directive ", words[0]);
        if (failed) return;
    }
    if (!s->port_count) s->ports[s->port_count++] = 80;
}

static int load(struct config *c) {
    char *raw = (char *)c;
    for (u32 i = 0; i < sizeof *c; i++) raw[i] = 0;
    row = 1; failed = 0;
    c->pid = "/tmp/nginx.pid";
    int f = call(OPENAT, -100, (long)file, 0, 0, 0);
    if (f < 0) return wrong("cannot open the file", "");
    long size = 0, n;
    while (size < (long)sizeof c->text - 1 && (n = call(READ, f, (long)c->text + size, sizeof c->text - 1 - size, 0, 0)) > 0) size += n;
    call(CLOSE, f, 0, 0, 0, 0);
    if (size == sizeof c->text - 1) return wrong("the file is too long", "");
    at = c->text;
    struct scope http = {0};
    http.root = "/www";
    http.index[0] = "index.html";
    int inside = 0;
    for (char e; !failed;) {
        e = statement();
        if (failed) break;
        if (!e) { if (inside) wrong("unexpected end of file, expecting \"}\"", ""); break; }
        if (e == '}') { if (!inside) wrong("unexpected \"}\"", ""); inside = 0; continue; }
        if (e == '{') {
            if (!inside && count == 1 && same(words[0], "http")) inside = 1;
            else if (!inside && count == 1 && same(words[0], "events")) inside = 2;
            else if (inside == 1 && count == 1 && same(words[0], "server")) read_server(c, &http);
            else wrong("unexpected block ", words[0]);
            continue;
        }
        if (one_of(words[0], idle) || (inside == 1 && common(&http))) continue;
        if (same(words[0], "daemon")) { if (need(1)) c->foreground = same(words[1], "off"); }
        else if (same(words[0], "pid")) { if (need(1)) c->pid = words[1]; }
        else if (same(words[0], "access_log")) { if (count > 1) c->log = same(words[1], "off") ? 0 : words[1]; }
        else wrong("unknown directive ", words[0]);
    }
    if (!failed && !c->server_count) wrong("no \"server\" in the configuration", "");
    return !failed;
}

// ---- One connection ----

static char request[8192], path[2048], name[2304], target[2048];
static struct text out;
static long got;
static int client, status, keep, only_head;
static long sent;
static char who[20];

static const char *reason(int code) {
    switch (code) {
        case 200: return "OK"; case 201: return "Created"; case 204: return "No Content"; case 301: return "Moved Permanently";
        case 302: return "Found"; case 303: return "See Other"; case 307: return "Temporary Redirect"; case 308: return "Permanent Redirect";
        case 400: return "Bad Request"; case 401: return "Unauthorized"; case 403: return "Forbidden"; case 404: return "Not Found";
        case 405: return "Not Allowed"; case 410: return "Gone"; case 411: return "Length Required"; case 414: return "Request-URI Too Large";
        case 418: return "I'm a teapot"; case 500: return "Internal Server Error"; case 502: return "Bad Gateway"; case 503: return "Service Unavailable";
        default: return "Status";
    }
}

static const char *kind(const char *of) {
    static const char *const types[] = {".html", "text/html; charset=utf-8", ".txt", "text/plain; charset=utf-8", ".css", "text/css",
        ".js", "text/javascript", ".json", "application/json", ".svg", "image/svg+xml", ".png", "image/png", ".jpg", "image/jpeg", ".gif", "image/gif", 0};
    long n = len(of);
    for (int i = 0; types[i]; i += 2) {
        long k = len(types[i]);
        if (n >= k && same(of + n - k, types[i])) return types[i + 1];
    }
    return "application/octet-stream";
}

// size -1: until the connection ends.
static void head(int code, const char *type, long size, const char *more) {
    status = code;
    if (size < 0) keep = 0;
    out.size = 0;
    adds(&out, "HTTP/1.1 "); adds(&out, decimal(code)); adds(&out, " "); adds(&out, reason(code));
    adds(&out, "\r\nServer: nginx (MarkNet)\r\n");
    if (type) { adds(&out, "Content-Type: "); adds(&out, type); adds(&out, "\r\n"); }
    if (size >= 0) { adds(&out, "Content-Length: "); adds(&out, decimal(size)); adds(&out, "\r\n"); }
    adds(&out, more);
    adds(&out, keep ? "Connection: keep-alive\r\n\r\n" : "Connection: close\r\n\r\n");
    if (send(client, out.data, out.size)) keep = 0;
}

static void body(const char *s, long n) {
    if (only_head) return;
    if (send(client, s, n)) keep = 0;
    sent += n;
}

static void page(int code, const char *more) {
    static struct text p;
    p.size = 0;
    const char *n = decimal(code);
    adds(&p, "<html>\n<head><title>"); adds(&p, n); adds(&p, " "); adds(&p, reason(code)); adds(&p, "</title></head>\n<body>\n<center><h1>");
    adds(&p, n = decimal(code)); adds(&p, " "); adds(&p, reason(code)); adds(&p, "</h1></center>\n<hr><center>nginx (MarkNet)</center>\n</body>\n</html>\n");
    head(code, "text/html", p.size, more);
    body(p.data, p.size);
}

static void quoted(struct text *t, const char *s) {
    for (; *s; s++) {
        if (*s == '<') adds(t, "&lt;");
        else if (*s == '&') adds(t, "&amp;");
        else if (*s == '"') adds(t, "&quot;");
        else addn(t, s, 1);
    }
}

static void list(int dir) {
    static struct text p;
    head(200, "text/html; charset=utf-8", -1, "");
    p.size = 0;
    adds(&p, "<html>\n<head><title>Index of "); quoted(&p, path); adds(&p, "</title></head>\n<body>\n<h1>Index of "); quoted(&p, path);
    adds(&p, "</h1><hr>\n<ul>\n<li><a href=\"../\">../</a></li>\n");
    for (long n; (n = call(GETDENTS64, dir, (long)buffer, sizeof buffer, 0, 0)) > 0;) {
        for (long i = 0; i < n;) {
            char *entry = buffer + i;
            const char *of = entry + 19, *slash = entry[18] == 4 ? "/" : "";
            i += *(unsigned short *)(entry + 16);
            if (of[0] == '.') continue;
            adds(&p, "<li><a href=\""); quoted(&p, of); adds(&p, slash); adds(&p, "\">"); quoted(&p, of); adds(&p, slash); adds(&p, "</a></li>\n");
            if (p.size > 12000) { body(p.data, p.size); p.size = 0; }
        }
    }
    adds(&p, "</ul><hr>\n</body>\n</html>\n");
    body(p.data, p.size);
}

static int open_file(const char *of) { return call(OPENAT, -100, (long)of, 0x800, 0, 0); }

// 0 if there is no such file.
static int file_page(int code) {
    int f = open_file(name);
    if (f < 0) return 0;
    i64 size = 0, begin;
    if (call(SEEK, f, 0, 0, (long)&size, 2) < 0) size = -1;
    call(SEEK, f, 0, 0, (long)&begin, 0);
    long n = call(READ, f, (long)buffer, sizeof buffer, 0, 0);
    if (n < 0) { call(CLOSE, f, 0, 0, 0, 0); return 0; }
    long left = size > 0x7fffffff || size < n ? -1 : (long)size;
    head(code, kind(name), left, "");
    // Never more than was promised, even if the file grows meanwhile.
    while (n > 0 && !only_head) {
        if (left >= 0 && n > left) n = left;
        if (send(client, buffer, n)) { keep = 0; break; }
        sent += n;
        if (left >= 0 && !(left -= n)) break;
        n = call(READ, f, (long)buffer, sizeof buffer, 0, 0);
    }
    if (left > 0 && !only_head) keep = 0;
    call(CLOSE, f, 0, 0, 0, 0);
    return 1;
}

static void join(const char *a, const char *b) {
    long n = len(a), m = len(b);
    if (n + m >= (long)sizeof name) { name[0] = 0; return; }
    for (long i = 0; i < n; i++) name[i] = a[i];
    for (long i = 0; i <= m; i++) name[n + i] = b[i];
}

static void files(const struct server *s, const struct location *l) {
    const struct scope *a = l ? &l->at : &s->at;
    if (a->alias) join(a->alias, path + len(l->path));
    else join(a->root, path);
    long end = len(name);
    // A directory without its slash.
    int dir = call(OPENAT, -100, (long)name, 0x10800, 0, 0);
    if (dir >= 0) {
        if (path[len(path) - 1] != '/') {
            struct text t;
            t.size = 0;
            adds(&t, "Location: "); adds(&t, path); adds(&t, "/\r\n");
            page(301, t.data);
        } else {
            int done = 0;
            for (int i = 0; i < NAMES && a->index[i] && !done; i++) {
                if (end + len(a->index[i]) >= (long)sizeof name) break;
                for (long k = 0; k <= len(a->index[i]); k++) name[end + k] = a->index[i][k];
                done = file_page(200);
            }
            if (!done) { if (a->autoindex) list(dir); else page(403, ""); }
        }
        call(CLOSE, dir, 0, 0, 0, 0);
        return;
    }
    if (path[len(path) - 1] != '/' && file_page(200)) return;
    if (s->missing) { join(s->at.root, s->missing); if (file_page(404)) return; }
    page(404, "");
}

static const char *head_end;
// The value of a header of the request, or 0. It ends at \r.
static const char *header(const char *wanted) {
    // Not in what follows the head: that is a body, or the next request.
    for (const char *p = request; p < head_end; p++) {
        if (*p != '\n' || !starts(p + 1, wanted)) continue;
        for (p += 1 + len(wanted); *p == ' '; p++) {}
        return p;
    }
    return 0;
}

static const char *line_end(const char *p) { while (*p && *p != '\r' && *p != '\n') p++; return p; }

static void proxy(const struct location *l, const char *verb_end, const char *headers, const char *begin, long length) {
    const char *u = l->at.proxy;
    int port = 80, outside = 0;
    if (starts(u, "ehttps://")) outside = 8443, u += 9;
    else if (starts(u, "ehttp://")) outside = 8080, u += 8;
    else u += 7;
    const char *slash = u;
    while (*slash && *slash != '/') slash++;
    static char authority[256], host[256];
    if (!copy(authority, u, slash, sizeof authority)) { page(502, ""); return; }
    const char *h = u, *stop;
    if (*h == '[') { for (stop = ++h; stop < slash && *stop != ']'; stop++) {} }
    else for (stop = h; stop < slash && *stop != ':'; stop++) {}
    copy(host, h, stop, sizeof host);
    if (*stop == ']') stop++;
    if (*stop == ':') for (port = 0, stop++; stop < slash && *stop >= '0' && *stop <= '9' && port < 65536; stop++) port = port * 10 + (*stop - '0');
    u8 ip[4];
    if (outside) { port = outside; for (int i = 0; i < 4; i++) ip[i] = router[i]; }
    else if (!lookup(host, ip)) { page(502, ""); return; }
    int up = dial(ip, port);
    if (up < 0) { page(502, ""); return; }
    limit_wait(up, 30);
    out.size = 0;
    addn(&out, request, verb_end - request); adds(&out, " ");
    if (outside) { adds(&out, "http://"); adds(&out, authority); }
    // With a path of its own, that takes the place of the location.
    if (*slash) { adds(&out, slash); adds(&out, len(target) >= len(l->path) ? target + len(l->path) : ""); }
    else adds(&out, target);
    adds(&out, " HTTP/1.0\r\nHost: "); adds(&out, authority); adds(&out, "\r\nX-Real-IP: "); adds(&out, who); adds(&out, "\r\nConnection: close\r\n");
    for (const char *p = headers; *p && *p != '\r';) {
        const char *e = line_end(p);
        if (!starts(p, "host:") && !starts(p, "connection:") && !starts(p, "keep-alive:") && !starts(p, "x-real-ip:") && !starts(p, "expect:")) {
            addn(&out, p, e - p); adds(&out, "\r\n");
        }
        p = e + (*e == '\r') + 1;
    }
    adds(&out, "\r\n");
    long have_now = request + got - begin;
    if (have_now > length) have_now = length;
    int bad = send(up, out.data, out.size) || send(up, begin, have_now);
    for (long left = length - have_now; left > 0 && !bad;) {
        long n = call(READ, client, (long)buffer, left < (long)sizeof buffer ? left : (long)sizeof buffer, 0, 0);
        if (n <= 0) { keep = 0; bad = 1; } else { bad = send(up, buffer, n); left -= n; }
    }
    from = up; have = next = 0;
    long size = -1;
    int code = 0;
    if (!bad && read_line() > 0 && starts(line, "HTTP/1.")) code = number((line[12] = 0, line + 9));
    if (code < 200) { call(CLOSE, up, 0, 0, 0, 0); page(502, ""); return; }
    static struct text more;
    more.size = 0;
    for (long n; (n = read_line()) > 0;) {
        if (starts(line, "content-length:")) { const char *v = line + 15; while (*v == ' ') v++; size = number(v); if (size < 0) size = -1; }
        else if (!starts(line, "connection:") && !starts(line, "server:") && !starts(line, "keep-alive:")) { addn(&more, line, n); adds(&more, "\r\n"); }
    }
    if (code == 204 || code == 304) size = 0;
    head(code, 0, size, more.data);
    long left = size;
    while (!only_head && left) {
        if (next == have) { if (byte() < 0) break; next--; }
        long n = have - next;
        if (left > 0 && n > left) n = left;
        if (send(client, buffer + next, n)) break;
        next += n; sent += n;
        if (left > 0) left -= n;
    }
    if (left > 0 && !only_head) keep = 0;
    call(CLOSE, up, 0, 0, 0, 0);
}

static int hex(char c) { return c >= '0' && c <= '9' ? c - '0' : (c | 32) >= 'a' && (c | 32) <= 'f' ? (c | 32) - 'a' + 10 : -1; }

static const struct server *choose(int port) {
    const struct server *first = 0;
    const char *host = header("host:");
    static char wanted[256];
    wanted[0] = 0;
    if (host) {
        const char *e = host;
        if (*e == '[') { while (*e && *e != ']' && *e != '\r') e++; if (*e == ']') e++; }
        else while (*e && *e != ':' && *e != '\r') e++;
        copy(wanted, host, e, sizeof wanted);
    }
    for (int i = 0; i < config->server_count; i++) {
        const struct server *s = &config->servers[i];
        for (int p = 0; p < s->port_count; p++) {
            if (s->ports[p] != port) continue;
            if (!first) first = s;
            for (int n = 0; n < s->name_count; n++) if (len(wanted) == len(s->names[n]) && starts(wanted, s->names[n])) return s;
        }
    }
    return first;
}

// Answers one request. Whatever is in the buffer after it stays there.
static int answer(int port) {
    const char *end = 0;
    for (;;) {
        for (long i = 0; i + 3 < got; i++)
            if (request[i] == '\r' && request[i + 1] == '\n' && request[i + 2] == '\r' && request[i + 3] == '\n') { end = request + i + 4; break; }
        if (end || got == sizeof request - 1) break;
        long n = call(READ, client, (long)request + got, sizeof request - 1 - got, 0, 0);
        if (n <= 0) return 0;
        got += n;
        request[got] = 0;
    }
    status = 0; sent = 0; keep = 0; only_head = 0;
    if (!end) { page(400, ""); return 0; }
    head_end = end;
    const char *verb = request, *v = verb;
    while (*v >= 'A' && *v <= 'Z') v++;
    const char *in = v + 1, *stop = in;
    while (*stop && *stop != ' ' && *stop != '\r') stop++;
    if (v == verb || *v != ' ' || *in != '/' || *stop != ' ' || !starts(stop + 1, "HTTP/1.")) { page(400, ""); return 0; }
    if (!copy(target, in, stop, sizeof target)) { page(414, ""); return 0; }
    const char *headers = line_end(stop) + 2;
    const char *connection = header("connection:"), *length_text = header("content-length:");
    long length = 0;
    if (length_text) for (const char *p = length_text; *p >= '0' && *p <= '9' && length < 100000000; p++) length = length * 10 + (*p - '0');
    keep = stop[8] == '1' ? !(connection && starts(connection, "close")) : connection && starts(connection, "keep-alive");
    int get = starts(verb, "GET "), chunked = header("transfer-encoding:") != 0;
    only_head = starts(verb, "HEAD ");
    long size = 0;
    int bad = 0;
    for (const char *p = target; *p && *p != '?';) {
        char c = *p++;
        if (c == '%') { if (hex(p[0]) < 0 || hex(p[1]) < 0) { bad = 1; break; } c = (char)(hex(p[0]) << 4 | hex(p[1])); p += 2; }
        if (!c || c == '\r' || c == '\n') { bad = 1; break; }
        // Nothing hidden, and no way up.
        if (c == '.' && size && path[size - 1] == '/') bad = 2;
        path[size++] = c;
    }
    path[size] = 0;
    const struct server *s = choose(port);
    const struct location *l = 0;
    for (int i = 0; s && i < s->location_count; i++) {
        const struct location *k = &s->locations[i];
        if (k->exact ? same(path, k->path) : !(l && l->exact) && starts(path, k->path) && (!l || len(k->path) > len(l->path))) l = k;
    }
    const struct scope *a = l && !(s->at.code) ? &l->at : s ? &s->at : 0;
    int passes = a && !a->code && a->proxy;
    // A body that nobody reads would be taken for the next request.
    if ((length || chunked) && !passes) { if (request + got - end < length || chunked) keep = 0; }
    if (chunked) keep = 0;
    if (!s) page(404, "");
    else if (bad) page(bad == 1 ? 400 : 404, "");
    else if (a->code) {
        struct text t;
        t.size = 0;
        if (a->code >= 300 && a->code < 400) {
            adds(&t, "Location: ");
            // $request_uri is the one variable there is.
            for (const char *p = a->text; *p;) if (starts(p, "$request_uri")) { adds(&t, target); p += 12; } else addn(&t, p++, 1);
            adds(&t, "\r\n");
            page(a->code, t.data);
        } else if (a->text[0]) { head(a->code, "text/plain; charset=utf-8", len(a->text), ""); body(a->text, len(a->text)); }
        else page(a->code, "");
    } else if (passes) { if (chunked) page(411, ""); else proxy(l, v, headers, end, length); }
    else if (!get && !only_head) page(405, "");
    else files(s, l);
    if (config->log) {
        i64 where = 0;
        int f = call(OPENAT, -100, (long)config->log, 0x441, 0644, 0);
        // The disk may be memory, so the log starts over in time.
        if (f >= 0 && call(SEEK, f, 0, 0, (long)&where, 2) >= 0 && where > LOG_SIZE) {
            call(CLOSE, f, 0, 0, 0, 0);
            f = call(OPENAT, -100, (long)config->log, 0x641, 0644, 0);
        }
        out.size = 0;
        adds(&out, who); adds(&out, " \""); addn(&out, request, line_end(request) - request); adds(&out, "\" ");
        adds(&out, decimal(status)); adds(&out, " "); adds(&out, decimal(sent)); adds(&out, "\n");
        send(f, out.data, out.size);
        call(CLOSE, f, 0, 0, 0, 0);
    }
    long used = end - request + length;
    if (used >= got) used = got;
    for (long i = used; i < got; i++) request[i - used] = request[i];
    got -= used;
    request[got] = 0;
    return keep;
}

// ---- The program ----

static int listeners[SERVERS * NAMES], ports[SERVERS * NAMES], open_count;

// Opens the ports of the new configuration and closes the others.
static int open_ports(const struct config *c) {
    int fresh[SERVERS * NAMES], numbers[SERVERS * NAMES], n = 0;
    for (int i = 0; i < c->server_count; i++) for (int p = 0; p < c->servers[i].port_count; p++) {
        int port = c->servers[i].ports[p], f = -1;
        for (int k = 0; k < n; k++) if (numbers[k] == port) f = -2;
        if (f == -2) continue;
        for (int k = 0; k < open_count; k++) if (ports[k] == port) f = listeners[k];
        if (f < 0) f = serve_port(port);
        if (f < 0) {
            text(2, "nginx: [emerg] cannot use port "); text(2, decimal(port)); text(2, "\n");
            for (int k = 0; k < n; k++) {
                int old = 0;
                for (int o = 0; o < open_count; o++) old |= listeners[o] == fresh[k];
                if (!old) call(CLOSE, fresh[k], 0, 0, 0, 0);
            }
            return 0;
        }
        fresh[n] = f; numbers[n++] = port;
    }
    for (int k = 0; k < open_count; k++) {
        int used = 0;
        for (int i = 0; i < n; i++) used |= fresh[i] == listeners[k];
        if (!used) call(CLOSE, listeners[k], 0, 0, 0, 0);
    }
    for (int i = 0; i < n; i++) listeners[i] = fresh[i], ports[i] = numbers[i];
    open_count = n;
    return 1;
}

static void hangup(int signal) { (void)signal; again = 1; }

static int tell(int signal) {
    char digits[16];
    int f = call(OPENAT, -100, (long)config->pid, 0, 0, 0);
    long n = f < 0 ? 0 : call(READ, f, (long)digits, 15, 0, 0);
    int pid = 0;
    for (long i = 0; i < n && digits[i] >= '0' && digits[i] <= '9'; i++) pid = pid * 10 + (digits[i] - '0');
    if (pid > 1 && call(KILL, pid, signal, 0, 0, 0) == 0) return 0;
    text(2, "nginx: [error] not running\n");
    return 1;
}

void start(long *stack) {
    long n = stack[0];
    char **args = (char **)(stack + 1);
    const char *order = 0;
    for (long i = 1; i < n; i++) {
        if (same(args[i], "-t")) test = 1;
        else if (same(args[i], "-c") && i + 1 < n) file = args[++i];
        else if (same(args[i], "-s") && i + 1 < n) order = args[++i];
        else { text(2, "usage: nginx [-t] [-c file] [-s reload|stop]\n"); quit(same(args[i], "-h") ? 0 : 1); }
    }
    int fine = load(config);
    if (order && same(order, "stop")) quit(tell(15));
    if (test && fine) { text(2, "nginx: configuration file "); text(2, file); text(2, " test is successful\n"); }
    if (!fine || test) quit(!fine);
    if (order) { if (!same(order, "reload")) { text(2, "nginx: invalid option: -s "); text(2, order); text(2, "\n"); quit(1); } quit(tell(1)); }
    if (!open_ports(config)) quit(1);
    if (!config->foreground && fork()) quit(0);
    static u32 action[8];
    action[0] = 1;
    call(SIGACTION, 13, (long)action, 0, 8, 0);
    action[0] = (u32)hangup;
    call(SIGACTION, 1, (long)action, 0, 8, 0);
    int f = call(OPENAT, -100, (long)config->pid, 0x241, 0644, 0);
    if (f >= 0) { text(f, decimal(call(GETPID, 0, 0, 0, 0, 0))); text(f, "\n"); call(CLOSE, f, 0, 0, 0, 0); }
    int workers = 0;
    for (;;) {
        if (again) {
            again = 0;
            struct config *other = config == &configs[0] ? &configs[1] : &configs[0];
            // A broken one changes nothing.
            if (load(other) && open_ports(other)) config = other;
        }
        workers -= reap();
        struct { int f; short events, got; } wait[SERVERS * NAMES];
        for (int i = 0; i < open_count; i++) wait[i].f = listeners[i], wait[i].events = 1, wait[i].got = 0;
        i64 second[2] = {1, 0};
        if (call(PPOLL, (long)wait, workers < WORKERS ? open_count : 0, (long)second, 0, 8) <= 0) continue;
        for (int i = 0; i < open_count; i++) {
            if (!wait[i].got) continue;
            u8 address[16];
            int size = 16;
            client = call(ACCEPT, wait[i].f, (long)address, (long)&size, 0, 0);
            if (client < 0) continue;
            int child = fork();
            if (child == 0) {
                for (int k = 0; k < open_count; k++) call(CLOSE, listeners[k], 0, 0, 0, 0);
                limit_wait(client, 10);
                peer(address + 4, who);
                while (answer(ports[i])) {}
                quit(0);
            }
            if (child > 0) workers++;
            call(CLOSE, client, 0, 0, 0, 0);
        }
    }
}
