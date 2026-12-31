// Copyright (C) 2026 Mainline Linux Android Bridge Project
// SPDX-License-Identifier: Apache-2.0
//
// Minimal, strict, allocation-light JSON value extractors for top-level fields
// on the hot JNI socket receive path (type, fd_count, frame_ready fields).

#pragma once

#include <cctype>
#include <cstdint>
#include <cstdlib>
#include <string>
#include <string_view>

namespace linuxhost::json_min {

inline void skipWs(std::string_view s, size_t& pos) {
    while (pos < s.size() && (s[pos] == ' ' || s[pos] == '\t' || s[pos] == '\r' || s[pos] == '\n')) {
        ++pos;
    }
}

inline bool skipString(std::string_view s, size_t& pos) {
    if (pos >= s.size() || s[pos] != '"') return false;
    ++pos;
    while (pos < s.size()) {
        char c = s[pos++];
        if (c == '\\') {
            if (pos >= s.size()) return false;
            ++pos;
        } else if (c == '"') {
            return true;
        }
    }
    return false;
}

inline bool skipValue(std::string_view s, size_t& pos) {
    skipWs(s, pos);
    if (pos >= s.size()) return false;
    char c = s[pos];
    if (c == '"') return skipString(s, pos);
    if (c == '{' || c == '[') {
        char closeCh = (c == '{') ? '}' : ']';
        int depth = 0;
        while (pos < s.size()) {
            char cur = s[pos];
            if (cur == '"') {
                if (!skipString(s, pos)) return false;
                continue;
            }
            if (cur == c) {
                ++depth;
            } else if (cur == closeCh) {
                --depth;
                if (depth == 0) {
                    ++pos;
                    return true;
                }
            }
            ++pos;
        }
        return false;
    }
    while (pos < s.size() && s[pos] != ',' && s[pos] != '}' && s[pos] != ']' &&
           !std::isspace(static_cast<unsigned char>(s[pos]))) {
        ++pos;
    }
    return true;
}

// Finds a top-level object member value slice (starts at value token).
inline bool findTopLevelField(std::string_view json, std::string_view key, size_t& outValPos) {
    size_t pos = 0;
    skipWs(json, pos);
    if (pos >= json.size() || json[pos] != '{') return false;
    ++pos;
    while (pos < json.size()) {
        skipWs(json, pos);
        if (pos >= json.size() || json[pos] == '}') return false;
        if (json[pos] == ',') {
            ++pos;
            continue;
        }
        if (json[pos] != '"') return false;
        size_t keyStart = pos + 1;
        if (!skipString(json, pos)) return false;
        size_t keyEnd = pos - 1;
        std::string_view curKey = json.substr(keyStart, keyEnd - keyStart);

        skipWs(json, pos);
        if (pos >= json.size() || json[pos] != ':') return false;
        ++pos;
        skipWs(json, pos);
        if (pos >= json.size()) return false;

        if (curKey == key) {
            outValPos = pos;
            return true;
        }
        if (!skipValue(json, pos)) return false;
    }
    return false;
}

inline bool getString(std::string_view json, std::string_view key, std::string& out) {
    size_t pos = 0;
    if (!findTopLevelField(json, key, pos)) return false;
    if (pos >= json.size() || json[pos] != '"') return false;
    ++pos;
    out.clear();
    while (pos < json.size()) {
        char c = json[pos++];
        if (c == '\\') {
            if (pos >= json.size()) return false;
            out.push_back(json[pos++]);
        } else if (c == '"') {
            return true;
        } else {
            out.push_back(c);
        }
    }
    return false;
}

inline bool getUint64(std::string_view json, std::string_view key, uint64_t& out) {
    size_t pos = 0;
    if (!findTopLevelField(json, key, pos)) return false;
    if (pos >= json.size() || !std::isdigit(static_cast<unsigned char>(json[pos]))) return false;
    uint64_t val = 0;
    while (pos < json.size() && std::isdigit(static_cast<unsigned char>(json[pos]))) {
        val = val * 10u + static_cast<uint64_t>(json[pos] - '0');
        ++pos;
    }
    out = val;
    return true;
}

inline bool getBool(std::string_view json, std::string_view key, bool& out) {
    size_t pos = 0;
    if (!findTopLevelField(json, key, pos)) return false;
    if (json.substr(pos).starts_with("true")) {
        out = true;
        return true;
    }
    if (json.substr(pos).starts_with("false")) {
        out = false;
        return true;
    }
    return false;
}

}  // namespace linuxhost::json_min
