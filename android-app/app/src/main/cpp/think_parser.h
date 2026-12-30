#pragma once

#include <functional>
#include <string>

namespace matrix {

class ThinkStreamParser {
public:
    using EmitFn = std::function<void(const std::string&)>;

    ThinkStreamParser(EmitFn on_thinking, EmitFn on_content);

    void feedContent(const std::string& chunk);
    void feedReasoning(const std::string& chunk);
    void flush();
    void reset();

    bool isInThink() const { return in_think_; }

private:
    EmitFn on_thinking_;
    EmitFn on_content_;
    bool in_think_ = false;
    std::string pending_;
};

} // namespace matrix
