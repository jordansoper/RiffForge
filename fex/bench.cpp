// Bench without the app: bench <folder for its files> <seconds> <frames> <plug-in file> <instrument> <effect> <what starts the host, and its first words...>
// Plays to nobody, a block each time one would be due.
#include <sched.h>
#include <sys/resource.h>
#include <sys/wait.h>
#include <unistd.h>

#include <cstdio>
#include <cstdlib>
#include <string>
#include <thread>

#include "Bench.h"

using namespace riff;

static std::string windows(std::string path) { for (auto& c : path) if (c == '/') c = '\\'; return "Z:" + path; }

int main(int n, char** all) {
    if (n < 8) return 2;
    const std::string dir = all[1], file = all[4];
    const double seconds = std::atof(all[2]), rate = 48000.0;
    const int frames = std::atoi(all[3]);
    int tell[2];
    const auto start = [&](const std::string& id, const std::string& wire) {
        int p[2];
        if (pipe(p) != 0) std::exit(1);
        const pid_t child = fork();
        if (!child) {
            dup2(p[0], 0); close(p[0]); close(p[1]);
            std::vector<std::string> words(all + 7, all + n);
            for (const auto& w : {std::string("run"), std::string("clap"), windows(file), id, windows(wire), std::string("Bench")}) words.push_back(w);
            std::vector<char*> args;
            for (auto& w : words) args.push_back(w.data());
            args.push_back(nullptr);
            execv(args[0], args.data());
            std::_Exit(127);
        }
        close(p[0]);
        dprintf(p[1], "start\t%d\t0\n", static_cast<int>(rate));
        return p[1];
    };
    const std::string id = std::to_string(getpid()), a = dir + "/wa" + id, b = dir + "/wb" + id;
    GuestClient plays(a, true, false), effect(b, false, false);
    tell[0] = start(all[5], a); tell[1] = start(all[6], b);
    for (int i = 0; i < 1000 && !(plays.ready() && effect.ready()); ++i) std::this_thread::sleep_for(std::chrono::milliseconds(20));
    if (!plays.ready() || !effect.ready()) { std::puts("They did not start."); return 1; }
    std::puts("Started."); std::fflush(stdout);
    sched_param how{}; how.sched_priority = 2;
    if (sched_setscheduler(0, SCHED_FIFO, &how) != 0) setpriority(PRIO_PROCESS, 0, -19);
    auto bench = std::make_unique<Bench>(&plays, &effect, rate);
    std::vector<float> out(static_cast<size_t>(frames) * 2);
    float loudest = 0;
    auto next = std::chrono::steady_clock::now();
    while (bench->seconds < seconds) {
        bench->render(out.data(), frames, 2);
        for (const float v : out) loudest = std::max(loudest, std::abs(v));
        next += std::chrono::nanoseconds(static_cast<int64_t>(frames / rate * 1e9));
        std::this_thread::sleep_until(next);
        if (std::chrono::steady_clock::now() > next + std::chrono::milliseconds(20)) next = std::chrono::steady_clock::now();
    }
    std::printf("blocks %u of %d frames, gaps %u, loudest %.3f\n", bench->blocks.load(), frames, bench->gaps.load(), static_cast<double>(loudest));
    const auto line = [](const char* what, const Bench::Part& p) { std::printf("%-10s half %.0f%%  99%% %.0f%%  99.9%% %.0f%%  worst %.0f%%\n", what, p.below(0.5), p.below(0.99), p.below(0.999), static_cast<double>(p.worst) * 100.0); };
    line("instrument", bench->plays); line("effect", bench->effect); line("both", bench->both);
    std::fflush(stdout);
    for (const int t : tell) { dprintf(t, "quit\n"); close(t); }
    while (wait(nullptr) > 0) {}
    return loudest > 0.001f ? 0 : 3;
}
