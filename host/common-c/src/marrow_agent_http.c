/* Marrow C11 loopback-only agent control.json & HTTP request helper. */

#if defined(_WIN32) && !defined(_CRT_SECURE_NO_WARNINGS)
#define _CRT_SECURE_NO_WARNINGS 1
#endif

#include "marrow_host_core.h"

#include <ctype.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

bool marrow_agent_is_loopback_host(const char *host) {
    if (host == NULL || host[0] == '\0') {
        return false;
    }
    return strcmp(host, "127.0.0.1") == 0
        || strcmp(host, "localhost") == 0
        || strcmp(host, "::1") == 0
        || strcmp(host, "[::1]") == 0;
}

static const char *find_json_key(const char *json, size_t len, const char *key) {
    char pat[96];
    int pn = snprintf(pat, sizeof(pat), "\"%s\"", key);
    if (pn <= 0 || (size_t)pn >= sizeof(pat)) {
        return NULL;
    }
    size_t plen = (size_t)pn;
    if (len < plen) {
        return NULL;
    }
    for (size_t i = 0u; i + plen <= len; ++i) {
        if (memcmp(json + i, pat, plen) == 0) {
            const char *p = json + i + plen;
            const char *end = json + len;
            while (p < end && (*p == ' ' || *p == '\t' || *p == '\r' || *p == '\n')) {
                ++p;
            }
            if (p < end && *p == ':') {
                ++p;
                while (p < end && (*p == ' ' || *p == '\t' || *p == '\r' || *p == '\n')) {
                    ++p;
                }
                return p;
            }
        }
    }
    return NULL;
}

static bool parse_json_u64(const char *json, size_t len, const char *key, uint64_t *out) {
    const char *p = find_json_key(json, len, key);
    const char *end = json + len;
    if (p == NULL || p >= end || !isdigit((unsigned char)*p)) {
        return false;
    }
    uint64_t val = 0ULL;
    while (p < end && isdigit((unsigned char)*p)) {
        uint64_t d = (uint64_t)(*p - '0');
        if (val > (UINT64_MAX - d) / 10ULL) {
            return false;
        }
        val = val * 10ULL + d;
        ++p;
    }
    *out = val;
    return true;
}

static bool parse_json_str(const char *json, size_t len, const char *key, char *out, size_t out_cap) {
    const char *p = find_json_key(json, len, key);
    const char *end = json + len;
    if (p == NULL || p >= end || *p != '"' || out_cap == 0u) {
        return false;
    }
    ++p;
    size_t n = 0u;
    while (p < end && *p != '"') {
        if (*p == '\\' || (unsigned char)*p < 0x20u) {
            return false;
        }
        if (n + 1u >= out_cap) {
            return false;
        }
        out[n++] = *p++;
    }
    if (p >= end || *p != '"') {
        return false;
    }
    out[n] = '\0';
    return true;
}

bool marrow_agent_parse_control_json(const char *json, size_t json_len, MarrowAgentControlInfo *out) {
    if (json == NULL || out == NULL || json_len == 0u || json_len > 65536u) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    uint64_t proto = 1ULL;
    uint64_t port = 0ULL;
    uint64_t pid = 0ULL;
    (void)parse_json_u64(json, json_len, "protocol_version", &proto);
    if (!parse_json_u64(json, json_len, "port", &port) || port == 0ULL || port > 65535ULL) {
        return false;
    }
    (void)parse_json_u64(json, json_len, "pid", &pid);
    if (!parse_json_str(json, json_len, "host", out->host, sizeof(out->host))) {
        memcpy(out->host, "127.0.0.1", 10u);
    }
    if (!marrow_agent_is_loopback_host(out->host)) {
        return false;
    }
    if (!parse_json_str(json, json_len, "token", out->token, sizeof(out->token)) || out->token[0] == '\0') {
        return false;
    }
    out->protocol_version = (uint32_t)proto;
    out->port = (uint32_t)port;
    out->pid = pid;
    return true;
}

static bool is_safe_ascii_token(const char *s) {
    if (s == NULL || s[0] == '\0') {
        return false;
    }
    for (const char *p = s; *p != '\0'; ++p) {
        unsigned char c = (unsigned char)*p;
        if (c < 0x21u || c > 0x7Eu || c == '"' || c == '\\') {
            return false;
        }
    }
    return true;
}

bool marrow_agent_write_control_json(const char *path, const MarrowAgentControlInfo *info) {
    if (path == NULL || info == NULL || info->port == 0u || info->port > 65535u) {
        return false;
    }
    if (!marrow_agent_is_loopback_host(info->host) || !is_safe_ascii_token(info->token)) {
        return false;
    }
    char buf[512];
    int n = snprintf(
        buf,
        sizeof(buf),
        "{\"protocol_version\":%u,\"host\":\"%s\",\"port\":%u,\"pid\":%llu,\"token\":\"%s\"}\n",
        info->protocol_version == 0u ? 1u : info->protocol_version,
        info->host,
        info->port,
        (unsigned long long)info->pid,
        info->token
    );
    if (n <= 0 || (size_t)n >= sizeof(buf)) {
        return false;
    }
    FILE *fp = fopen(path, "wb");
    if (fp == NULL) {
        return false;
    }
    size_t wrote = fwrite(buf, 1u, (size_t)n, fp);
    int rc = fclose(fp);
    return wrote == (size_t)n && rc == 0;
}

bool marrow_agent_read_control_json(const char *path, MarrowAgentControlInfo *out) {
    if (path == NULL || out == NULL) {
        return false;
    }
    FILE *fp = fopen(path, "rb");
    if (fp == NULL) {
        return false;
    }
    char buf[4096];
    size_t n = fread(buf, 1u, sizeof(buf) - 1u, fp);
    fclose(fp);
    buf[n] = '\0';
    return marrow_agent_parse_control_json(buf, n, out);
}

size_t marrow_agent_build_auth_get_request(
    const MarrowAgentControlInfo *info,
    const char *target_path,
    char *out_buf,
    size_t out_cap
) {
    if (info == NULL || target_path == NULL || target_path[0] != '/' || out_buf == NULL || out_cap == 0u) {
        return 0u;
    }
    if (!marrow_agent_is_loopback_host(info->host) || !is_safe_ascii_token(info->token)) {
        return 0u;
    }
    int n = snprintf(
        out_buf,
        out_cap,
        "GET %s HTTP/1.1\r\nHost: %s:%u\r\nAuthorization: Bearer %s\r\nConnection: close\r\n\r\n",
        target_path,
        info->host,
        info->port,
        info->token
    );
    if (n <= 0 || (size_t)n >= out_cap) {
        return 0u;
    }
    return (size_t)n;
}
