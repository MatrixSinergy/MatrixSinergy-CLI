#include "think_parser.h"

#include <algorithm>

namespace matrix {

namespace {
constexpr const char* kOpenTag = "<think>";
constexpr size_t kOpenLen = 7;
constexpr const char* kCloseTag = "</think>";
constexpr size_t kCloseLen = 8;
} // namespace

ThinkStreamParser::ThinkStreamParser(EmitFn on_thinking, EmitFn on_content)
    : on_thinking_(std::move(on_thinking)), on_content_(std::move(on_content)) {}

void ThinkStreamParser::feedReasoning(const std::string& chunk) {
    if (!chunk.empty() && on_thinking_) {
        on_thinking_(chunk);
    }
}

void ThinkStreamParser::feedContent(const std::string& chunk) {
    if (chunk.empty()) return;
    std::string buf = pending_ + chunk;
    pending_.clear();

    while (!buf.empty()) {
        if (!in_think_) {
            const size_t pos = buf.find(kOpenTag);
            if (pos != std::string::npos) {
                if (pos > 0 && on_content_) on_content_(buf.substr(0, pos));
                in_think_ = true;
                buf.erase(0, pos + kOpenLen);
                continue;
            }
            size_t keep = 0;
            const size_t max_k = std::min(kOpenLen - 1, buf.size());
            for (size_t k = 1; k <= max_k; ++k) {
                if (buf.compare(buf.size() - k, k, kOpenTag, k) == 0) {
                    keep = k;
                }
            }
            if (keep > 0) {
                if (buf.size() > keep && on_content_) {
                    on_content_(buf.substr(0, buf.size() - keep));
                }
                pending_ = buf.substr(buf.size() - keep);
            } else if (on_content_) {
                on_content_(buf);
            }
            return;
        } else {
            const size_t pos = buf.find(kCloseTag);
            if (pos != std::string::npos) {
                if (pos > 0 && on_thinking_) on_thinking_(buf.substr(0, pos));
                in_think_ = false;
                buf.erase(0, pos + kCloseLen);
                while (!buf.empty() && (buf.front() == '\n' || buf.front() == '\r')) {
                    buf.erase(0, 1);
                }
                continue;
            }
            size_t keep = 0;
            const size_t max_k = std::min(kCloseLen - 1, buf.size());
            for (size_t k = 1; k <= max_k; ++k) {
                if (buf.compare(buf.size() - k, k, kCloseTag, k) == 0) {
                    keep = k;
                }
            }
            if (keep > 0) {
                if (buf.size() > keep && on_thinking_) {
                    on_thinking_(buf.substr(0, buf.size() - keep));
                }
                pending_ = buf.substr(buf.size() - keep);
            } else if (on_thinking_) {
                on_thinking_(buf);
            }
            return;
        }
    }
}

void ThinkStreamParser::flush() {
    if (pending_.empty()) return;
    if (in_think_) {
        if (on_thinking_) on_thinking_(pending_);
    } else {
        if (on_content_) on_content_(pending_);
    }
    pending_.clear();
}

void ThinkStreamParser::reset() {
    in_think_ = false;
    pending_.clear();
}

} // namespace matrix
