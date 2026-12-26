// Shows, and changes, the web traffic that passes through this computer. It has to sit between
// two runs of LAN cable: everything passes from one to the other for as long as this runs.
// mitm [-v] [-p port] [-r old new]
#include "http.h"

enum { LISTENER = 8088, WORKERS = 32, RULES = 8 };
static const u8 chip[4] = {10, 255, 255, 254};

static int verbose, wanted = 80, stop, rules;
static const char *olds[RULES], *news[RULES];
static struct text out;

static void quit(int code) { for (;;) call(EXIT, code, 0, 0, 0, 0); }

// Asks the network chip something. Returns the size of its answer.
static long ask(const u8 *question, long size, u8 *answer, long room) {
    u8 address[16] = {2, 0, 0, 1, chip[0], chip[1], chip[2], chip[3]};
    int s = call(SOCKET, 2, 2, 0, 0, 0);
    limit_wait(s, 2);
    long n = -1;
    if (call(CONNECT, s, (long)address, 16, 0, 0) >= 0) for (int i = 0; i < 3 && n <= 0; i++) {
        call(WRITE, s, (long)question, size, 0, 0);
        n = call(READ, s, (long)answer, room, 0, 0);
    }
    call(CLOSE, s, 0, 0, 0, 0);
    return n;
}

// How many runs of cable there are, or -1.
static int tap(int port) {
    u8 question[5] = {'T', port >> 8, port, LISTENER >> 8, LISTENER & 255}, answer[4];
    return ask(question, 5, answer, 4) > 0 ? answer[0] : -1;
}

// Text that others wrote goes to the screen, so it must not steer the terminal.
static void show(const char *mark, const char *s, long n) {
    out.size = 0;
    adds(&out, mark);
    for (long i = 0; i < n && i < 2000; i++) {
        char c = s[i];
        if (c == '\n') { adds(&out, "\n"); adds(&out, mark); }
        else if (c != '\r') addn(&out, (u8)c < 32 || (u8)c > 126 ? "." : &c, 1);
    }
    adds(&out, "\n");
    send(1, out.data, out.size);
}

static char tail[256];
static long tail_size;

// Sends text on with the replacements made. What may be the start of one is kept back until more comes.
static int change(int to, const char *s, long n, int last) {
    static struct text t;
    t.size = 0;
    static char all[16384 + 256];
    long size = 0;
    for (long i = 0; i < tail_size; i++) all[size++] = tail[i];
    for (long i = 0; i < n; i++) all[size++] = s[i];
    long i = 0;
    while (i < size) {
        int hit = -1, partial = 0;
        for (int r = 0; r < rules && hit < 0; r++) {
            long k = 0, m = len(olds[r]);
            while (k < m && i + k < size && all[i + k] == olds[r][k]) k++;
            if (k == m) hit = r;
            else if (i + k == size) partial = 1;
        }
        if (partial && !last && hit < 0) break;
        if (hit >= 0) { adds(&t, news[hit]); i += len(olds[hit]); }
        else addn(&t, all + i++, 1);
        if (t.size > 15000) { if (send(to, t.data, t.size)) return -1; t.size = 0; }
    }
    tail_size = 0;
    for (; i < size; i++) tail[tail_size++] = all[i];
    return send(to, t.data, t.size);
}

static void handle(int client, const u8 *who) {
    char name[20], server[20];
    peer(who + 4, name);
    u8 question[7] = {'Q', who[4], who[5], who[6], who[7], who[2], who[3]}, meant[6];
    if (ask(question, 7, meant, 6) < 6 || !meant[0]) return;
    peer(meant, server);
    limit_wait(client, 20);
    from = client; have = next = 0;
    static struct text request, first;
    long length = 0;
    int chunked = 0;
    if (read_line() <= 0) return;
    adds(&first, line);
    // As an older version, so that the answer comes in one piece.
    long v = first.size;
    while (v && first.data[v - 1] != ' ') v--;
    if (!v) return;
    addn(&request, first.data, v); adds(&request, "HTTP/1.0\r\n");
    static struct text seen;
    for (long n; (n = read_line()) > 0;) {
        if (starts(line, "content-length:")) { const char *p = line + 15; while (*p == ' ') p++; for (length = 0; *p >= '0' && *p <= '9' && length < 100000000; p++) length = length * 10 + (*p - '0'); }
        if (starts(line, "transfer-encoding:")) chunked = 1;
        if (starts(line, "connection:") || starts(line, "keep-alive:") || starts(line, "accept-encoding:") || starts(line, "expect:")) continue;
        addn(&request, line, n); adds(&request, "\r\n");
        addn(&seen, line, n); adds(&seen, "\n");
    }
    adds(&request, "Connection: close\r\n\r\n");
    int up = chunked ? -1 : dial(meant, wanted);
    if (up < 0) {
        text(client, "HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\nContent-Length: 0\r\n\r\n");
        return;
    }
    limit_wait(up, 30);
    static struct text sent;
    if (send(up, request.data, request.size)) return;
    for (long left = length; left > 0;) {
        if (next == have) { if (byte() < 0) break; next--; }
        long n = have - next;
        if (n > left) n = left;
        addn(&sent, buffer + next, n);
        if (send(up, buffer + next, n)) break;
        next += n; left -= n;
    }
    from = up; have = next = 0;
    static struct text head;
    int code = 0, web = 0;
    if (read_line() <= 0) return;
    if (len(line) > 11) for (int i = 9; i < 12; i++) code = code * 10 + (line[i] - '0');
    adds(&head, line); adds(&head, "\r\n");
    static struct text size_line;
    long size = -1;
    for (long n; (n = read_line()) > 0;) {
        if (starts(line, "content-type:")) { const char *p = line + 13; while (*p == ' ') p++; web = starts(p, "text/"); }
        if (starts(line, "connection:") || starts(line, "keep-alive:")) continue;
        if (starts(line, "content-length:")) {
            const char *p = line + 15;
            while (*p == ' ') p++;
            for (size = 0; *p >= '0' && *p <= '9' && size < 0x0fffffff; p++) size = size * 10 + (*p - '0');
            adds(&size_line, line); adds(&size_line, "\r\n");
            continue;
        }
        addn(&head, line, n); adds(&head, "\r\n");
    }
    int edit = rules && web && !starts(first.data, "HEAD ");
    // The length would no longer be right.
    if (!edit) adds(&head, size_line.data);
    adds(&head, "Connection: close\r\n\r\n");
    int bad = send(client, head.data, head.size);
    long total = 0;
    static struct text body;
    while (!bad && !starts(first.data, "HEAD ") && total != size) {
        if (next == have) { if (byte() < 0) break; next--; }
        long n = have - next;
        if (size >= 0 && n > size - total) n = size - total;
        if (web && body.size < 1000) addn(&body, buffer + next, n > 1000 ? 1000 : n);
        bad = edit ? change(client, buffer + next, n, 0) : send(client, buffer + next, n);
        total += n;
        next = have > next + n ? next + n : have;
    }
    if (edit && !bad) change(client, "", 0, 1);
    static struct text log;
    adds(&log, name); adds(&log, " > "); adds(&log, server); adds(&log, "  "); addn(&log, first.data, v - 1); adds(&log, "  ");
    adds(&log, decimal(code)); adds(&log, " "); adds(&log, decimal(total));
    show("", log.data, log.size);
    if (verbose) show("  > ", seen.data, seen.size ? seen.size - 1 : 0);
    if (sent.size) show("  > ", sent.data, sent.size);
    if (verbose && body.size) show("  < ", body.data, body.size);
}

static void end(int signal) { (void)signal; stop = 1; }

void start(long *stack) {
    long n = stack[0];
    char **args = (char **)(stack + 1);
    for (long i = 1; i < n; i++) {
        if (same(args[i], "-v")) verbose = 1;
        else if (same(args[i], "-p") && i + 1 < n) { wanted = 0; for (const char *p = args[++i]; *p >= '0' && *p <= '9' && wanted < 65536; p++) wanted = wanted * 10 + (*p - '0'); }
        else if (same(args[i], "-r") && i + 2 < n && rules < RULES && args[i + 1][0] && len(args[i + 1]) < 200) { olds[rules] = args[i + 1]; news[rules++] = args[i + 2]; i += 2; }
        else { text(2, "usage: mitm [-v] [-p port] [-r old new]\n"); quit(1); }
    }
    int cables = wanted > 0 && wanted < 65536 ? tap(wanted) : -1;
    if (cables < 0) { text(2, "mitm: no network chip, or a bad port\n"); quit(1); }
    int server = serve_port(LISTENER);
    if (server < 0) { text(2, "mitm: it is running already\n"); quit(1); }
    text(1, cables < 2 ? "Only one run of LAN cable here. Put this computer between two of them.\n" : "In the middle. ");
    text(1, "Showing http on port "); text(1, decimal(wanted)); text(1, ". Ctrl+C stops it and cuts the line.\n");
    static u32 action[8];
    action[0] = 1;
    call(SIGACTION, 13, (long)action, 0, 8, 0);
    action[0] = (u32)end;
    call(SIGACTION, 2, (long)action, 0, 8, 0);
    call(SIGACTION, 15, (long)action, 0, 8, 0);
    int workers = 0, turn = 0;
    while (!stop) {
        workers -= reap();
        struct { int f; short events, got; } wait = {server, 1, 0};
        i64 second[2] = {1, 0};
        long ready = call(PPOLL, (long)&wait, workers < WORKERS ? 1 : 0, (long)second, 0, 8);
        // The chip forgets it otherwise.
        if (ready <= 0 || ++turn % 8 == 0) { if (!stop && fork() == 0) { tap(wanted); quit(0); } else workers++; }
        if (ready <= 0) continue;
        u8 address[16];
        int size = 16;
        int client = call(ACCEPT, server, (long)address, (long)&size, 0, 0);
        if (client < 0) continue;
        int child = fork();
        if (child == 0) {
            action[0] = 0;
            call(SIGACTION, 2, (long)action, 0, 8, 0);
            call(CLOSE, server, 0, 0, 0, 0);
            handle(client, address);
            quit(0);
        }
        if (child > 0) workers++;
        call(CLOSE, client, 0, 0, 0, 0);
    }
    tap(0);
    text(1, "\nThe line is cut.\n");
    quit(0);
}
