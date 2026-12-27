// Says that a Windows program for Intel runs, and how fast it counts.
#include <math.h>
#include <stdio.h>
#include <windows.h>
int main(void) {
    LARGE_INTEGER a, b, f;
    double s = 0;
    QueryPerformanceFrequency(&f); QueryPerformanceCounter(&a);
    for (int i = 1; i < 3000000; i++) s += sqrt(i) * 0.5;
    QueryPerformanceCounter(&b);
    printf("hello %d %.6f %.1f ms\n", (int)sizeof(void*), s, (double)(b.QuadPart - a.QuadPart) * 1e3 / (double)f.QuadPart);
    return 0;
}
