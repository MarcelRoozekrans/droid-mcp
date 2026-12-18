package io.github.droidmcp.shizuku;

interface IShellService {
    // Reserved transaction code that Shizuku calls to stop the user service.
    void destroy() = 16777114;

    // Runs `sh -c command` as the shell user. Returns "exit=<code>\n<output>".
    String exec(String command, int timeoutMs) = 1;
}
