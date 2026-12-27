/* The screen that Windows programs draw on, as RiffForge shows it. Shared by Wine's driver (riff.c) and the app (screen_jni.cpp).
 * It is a folder that the app makes. In it are this table, "table", and what is in each window, "s<number>": RGBA, a row after another. */
#pragma once
#include <stdint.h>

#define RIFF_SCREEN_MAGIC 0x31534652
#define RIFF_SCREEN_WINDOWS 64

struct riff_window
{
    int32_t hwnd;                      /* 0: free */
    int32_t pid;                       /* whose it is. One that is gone leaves its windows here */
    int32_t left, top, right, bottom;  /* on the screen */
    int32_t shown;
    int32_t z;                         /* greater is nearer */
    int32_t surface;                   /* the number of its file, 0 for none */
    int32_t x, y;                      /* where in the window the file begins */
    int32_t width, height;             /* of the file */
    int32_t drawn;                     /* goes up with each change of what is in it */
};

struct riff_screen
{
    int32_t magic, width, height;      /* set by the app */
    int32_t changes;                   /* goes up with each change of any window */
    int32_t surfaces;                  /* numbers given so far */
    struct riff_window windows[RIFF_SCREEN_WINDOWS];
};
