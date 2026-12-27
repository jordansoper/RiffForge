/* Puts Windows' windows into memory that RiffForge shows: see screen.h. What the player does comes as a program's
 * SendInput (riffforge-screen.exe), so there are no events here. LGPL 2.1 or later, as Wine is. */
#if 0
#pragma makedep unix
#endif

#include "config.h"

#include <fcntl.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

#include "ntstatus.h"
#include "windef.h"
#include "winbase.h"
#include "wingdi.h"
#include "winuser.h"
#include "wine/debug.h"
#include "wine/gdi_driver.h"
#include "wine/unixlib.h"
#include "ntuser.h"
#include "screen.h"

WINE_DEFAULT_DEBUG_CHANNEL(riff);

static struct riff_screen *screen;
static char folder[512];
static pthread_mutex_t table_lock = PTHREAD_MUTEX_INITIALIZER;  /* this process'. Others only touch their own windows, and z */

static void changed(void) { __atomic_add_fetch( &screen->changes, 1, __ATOMIC_RELEASE ); }

static struct riff_window *find_window( HWND hwnd, BOOL make )
{
    const int32_t id = HandleToLong( hwnd ), me = getpid();
    int i;

    for (i = 0; i < RIFF_SCREEN_WINDOWS; i++)
        if (__atomic_load_n( &screen->windows[i].hwnd, __ATOMIC_ACQUIRE ) == id)
        {
            /* Wine uses numbers again, also of programs that ended badly */
            if (screen->windows[i].pid == me) return &screen->windows[i];
            if (!make) return NULL;
            screen->windows[i].pid = me; screen->windows[i].shown = 0; screen->windows[i].surface = 0;
            return &screen->windows[i];
        }
    if (!make) return NULL;
    for (i = 0; i < RIFF_SCREEN_WINDOWS; i++)
    {
        int32_t none = 0;
        struct riff_window *w = &screen->windows[i];
        if (!__atomic_compare_exchange_n( &w->hwnd, &none, id, FALSE, __ATOMIC_ACQ_REL, __ATOMIC_RELAXED )) continue;
        w->shown = 0; w->surface = 0; w->z = 0; w->pid = me;
        return w;
    }
    ERR( "too many windows\n" );
    return NULL;
}

/* The order of windows is the server's. */
static void update_order(void)
{
    HWND list[512];
    ULONG count = 0, i;
    int k;

    if (NtUserBuildHwndList( 0, 0, FALSE, FALSE, 0, ARRAY_SIZE(list), list, &count )) return;
    for (i = 0; i < count; i++)
        for (k = 0; k < RIFF_SCREEN_WINDOWS; k++)
            if (list[i] && screen->windows[k].hwnd == HandleToLong( list[i] )) screen->windows[k].z = count - i;
}

/* ---- what is in a window ---- */

struct riff_surface
{
    struct window_surface header;
    int32_t number;
    int width, height;
    UINT32 *pixels;
};

static struct riff_surface *get_surface( struct window_surface *s ) { return (struct riff_surface *)s; }

static void riff_surface_set_clip( struct window_surface *surface, const RECT *rects, UINT count )
{
}

static BOOL riff_surface_flush( struct window_surface *window_surface, const RECT *rect, const RECT *dirty,
                                const BITMAPINFO *color_info, const void *color_bits, BOOL shape_changed,
                                const BITMAPINFO *shape_info, const void *shape_bits )
{
    struct riff_surface *surface = get_surface( window_surface );
    const UINT mask = window_surface->alpha_mask, alpha = window_surface->alpha_bits >> 24;
    const COLORREF key = window_surface->color_key;
    const UINT key_rgb = key == CLR_INVALID ? 0 : (GetRValue( key ) << 16) | (GetGValue( key ) << 8) | GetBValue( key );
    const int stride = color_info->bmiHeader.biWidth, shape_stride = shape_info ? (shape_info->bmiHeader.biWidth + 31) / 32 * 4 : 0;
    /* a new shape concerns all of it */
    const RECT area = shape_changed ? *rect : *dirty;
    struct riff_window *w;
    int x, y;

    for (y = max( rect->top, area.top ); y < min( rect->bottom, area.bottom ); y++)
    {
        const UINT32 *src = (const UINT32 *)color_bits + (y - rect->top) * stride - rect->left;
        const BYTE *shape = shape_bits ? (const BYTE *)shape_bits + (y - rect->top) * shape_stride : NULL;
        UINT32 *dst = surface->pixels + (y - rect->top) * surface->width - rect->left;
        for (x = max( rect->left, area.left ); x < min( rect->right, area.right ); x++)
        {
            const UINT32 c = src[x];
            UINT a = mask ? c >> 24 : 255;
            UINT32 rgb = (c & 0xff00) | ((c >> 16) & 0xff) | ((c & 0xff) << 16);
            if (key != CLR_INVALID && (c & 0xffffff) == key_rgb) a = 0;
            if (shape && !(shape[(x - rect->left) / 8] & (0x80 >> ((x - rect->left) & 7)))) a = 0;
            if (alpha != 255 || !a)  /* the colours are multiplied by it already, as the app wants them */
            {
                const UINT by = a ? alpha : 0;
                rgb = (((rgb & 0xff00ff) * by / 255) & 0xff00ff) | (((rgb & 0xff00) * by / 255) & 0xff00);
                a = a * alpha / 255;
            }
            dst[x] = rgb | (a << 24);
        }
    }

    pthread_mutex_lock( &table_lock );
    if ((w = find_window( window_surface->hwnd, FALSE )))
    {
        w->x = rect->left; w->y = rect->top; w->width = surface->width; w->height = surface->height;
        w->surface = surface->number;
        __atomic_add_fetch( &w->drawn, 1, __ATOMIC_RELEASE );
        changed();
    }
    pthread_mutex_unlock( &table_lock );
    return TRUE;
}

static void riff_surface_destroy( struct window_surface *window_surface )
{
    struct riff_surface *surface = get_surface( window_surface );
    char path[560];

    munmap( surface->pixels, (size_t)surface->width * surface->height * 4 );
    snprintf( path, sizeof(path), "%s/s%d", folder, surface->number );
    unlink( path );  /* the app may still show it, and keeps it for as long */
}

static const struct window_surface_funcs riff_surface_funcs =
{
    .size = sizeof(struct riff_surface),
    .set_clip = riff_surface_set_clip,
    .flush = riff_surface_flush,
    .destroy = riff_surface_destroy,
};

static BOOL riff_CreateWindowSurface( HWND hwnd, BOOL layered, const RECT *rect, struct window_surface **surface )
{
    char buffer[FIELD_OFFSET( BITMAPINFO, bmiColors[256] )], path[560];
    BITMAPINFO *info = (BITMAPINFO *)buffer;
    const int width = rect->right - rect->left, height = rect->bottom - rect->top;
    const size_t size = (size_t)width * height * 4;
    struct window_surface *previous = *surface, *made;
    struct riff_surface *mine;
    int32_t number;
    void *pixels;
    int fd;

    if (previous && previous->funcs == &riff_surface_funcs) return TRUE;
    if (!size) return TRUE;

    number = __atomic_add_fetch( &screen->surfaces, 1, __ATOMIC_ACQ_REL );
    snprintf( path, sizeof(path), "%s/s%d", folder, number );
    if ((fd = open( path, O_RDWR | O_CREAT | O_TRUNC | O_CLOEXEC, 0600 )) < 0) return TRUE;
    pixels = ftruncate( fd, size ) ? MAP_FAILED : mmap( NULL, size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0 );
    close( fd );
    if (pixels == MAP_FAILED) { unlink( path ); return TRUE; }

    memset( info, 0, sizeof(*info) );
    info->bmiHeader.biSize        = sizeof(info->bmiHeader);
    info->bmiHeader.biWidth       = width;
    info->bmiHeader.biHeight      = -height;
    info->bmiHeader.biPlanes      = 1;
    info->bmiHeader.biBitCount    = 32;
    info->bmiHeader.biSizeImage   = size;
    info->bmiHeader.biCompression = BI_RGB;
    if (!(made = window_surface_create( &riff_surface_funcs, hwnd, rect, info, 0 ))) { munmap( pixels, size ); unlink( path ); return TRUE; }
    mine = get_surface( made );
    mine->number = number; mine->width = width; mine->height = height; mine->pixels = pixels;
    if (previous) window_surface_release( previous );
    *surface = made;
    return TRUE;
}

/* ---- windows ---- */

static BOOL is_top( HWND hwnd )
{
    HWND parent = NtUserGetAncestor( hwnd, GA_PARENT );
    return parent && parent == NtUserGetDesktopWindow();
}

static BOOL riff_WindowPosChanging( HWND hwnd, UINT flags, BOOL shaped, const struct window_rects *rects )
{
    return is_top( hwnd );
}

static void riff_WindowPosChanged( HWND hwnd, HWND insert_after, HWND owner_hint, UINT flags, const struct window_rects *rects, struct window_surface *surface )
{
    const BOOL shown = !!(NtUserGetWindowLongW( hwnd, GWL_STYLE ) & WS_VISIBLE);
    struct riff_window *w;

    if (!is_top( hwnd )) return;
    pthread_mutex_lock( &table_lock );
    if ((w = find_window( hwnd, shown )))
    {
        w->left = rects->visible.left; w->top = rects->visible.top; w->right = rects->visible.right; w->bottom = rects->visible.bottom;
        w->shown = shown;
        if (!(flags & SWP_NOZORDER) || (flags & (SWP_SHOWWINDOW | SWP_HIDEWINDOW)) || !w->z) update_order();
        changed();
    }
    pthread_mutex_unlock( &table_lock );
}

static void riff_DestroyWindow( HWND hwnd )
{
    struct riff_window *w;

    pthread_mutex_lock( &table_lock );
    if ((w = find_window( hwnd, FALSE )))
    {
        w->shown = 0; w->surface = 0;
        __atomic_store_n( &w->hwnd, 0, __ATOMIC_RELEASE );
        changed();
    }
    pthread_mutex_unlock( &table_lock );
}

static void riff_ActivateWindow( HWND hwnd, HWND previous )
{
    update_order();
    changed();
}

/* There is nowhere that a window could be brought back from. */
static LRESULT riff_SysCommand( HWND hwnd, WPARAM wparam, LPARAM lparam, const POINT *pos )
{
    return (wparam & 0xfff0) == SC_MINIMIZE ? 0 : -1;
}

/* ---- the screen ---- */

typedef struct { struct gdi_physdev dev; } RIFF_PDEVICE;
static const struct user_driver_funcs riff_funcs;

static BOOL push_dc( PHYSDEV *pdev )
{
    RIFF_PDEVICE *physdev = calloc( 1, sizeof(*physdev) );
    if (!physdev) return FALSE;
    push_dc_driver( pdev, &physdev->dev, &riff_funcs.dc_funcs );
    return TRUE;
}
static BOOL riff_CreateDC( PHYSDEV *pdev, LPCWSTR device, LPCWSTR output, const DEVMODEW *init ) { return push_dc( pdev ); }
static BOOL riff_CreateCompatibleDC( PHYSDEV orig, PHYSDEV *pdev ) { return push_dc( pdev ); }
static BOOL riff_DeleteDC( PHYSDEV dev ) { free( dev ); return TRUE; }

static LONG riff_ChangeDisplaySettings( LPDEVMODEW displays, LPCWSTR primary, HWND hwnd, DWORD flags, LPVOID param ) { return DISP_CHANGE_SUCCESSFUL; }

static UINT riff_UpdateDisplayDevices( const struct gdi_device_manager *manager, void *param )
{
    static const DWORD source_flags = DISPLAY_DEVICE_ATTACHED_TO_DESKTOP | DISPLAY_DEVICE_PRIMARY_DEVICE | DISPLAY_DEVICE_VGA_COMPATIBLE;
    const RECT all = {0, 0, screen->width, screen->height};
    const struct gdi_monitor monitor = {.rc_monitor = all, .rc_work = all};
    const struct pci_id pci_id = {0};
    const DEVMODEW mode =
    {
        .dmSize = sizeof(mode),
        .dmFields = DM_DISPLAYORIENTATION | DM_PELSWIDTH | DM_PELSHEIGHT | DM_BITSPERPEL | DM_DISPLAYFLAGS | DM_DISPLAYFREQUENCY,
        .dmBitsPerPel = 32, .dmPelsWidth = screen->width, .dmPelsHeight = screen->height, .dmDisplayFrequency = 60,
    };
    DEVMODEW current = mode;

    current.dmFields |= DM_POSITION;
    manager->add_gpu( "RiffForge", &pci_id, NULL, param );
    manager->add_source( "Default", source_flags, 96, param );
    manager->add_monitor( &monitor, param );
    manager->add_modes( &current, 1, &mode, param );
    return STATUS_SUCCESS;
}

static BOOL riff_CreateDesktop( const WCHAR *name, UINT width, UINT height ) { return TRUE; }

static const struct user_driver_funcs riff_funcs =
{
    .dc_funcs.pCreateCompatibleDC = riff_CreateCompatibleDC,
    .dc_funcs.pCreateDC = riff_CreateDC,
    .dc_funcs.pDeleteDC = riff_DeleteDC,
    .dc_funcs.priority = GDI_PRIORITY_GRAPHICS_DRV,

    .pChangeDisplaySettings = riff_ChangeDisplaySettings,
    .pUpdateDisplayDevices = riff_UpdateDisplayDevices,
    .pCreateDesktop = riff_CreateDesktop,
    .pDestroyWindow = riff_DestroyWindow,
    .pActivateWindow = riff_ActivateWindow,
    .pSysCommand = riff_SysCommand,
    .pWindowPosChanging = riff_WindowPosChanging,
    .pCreateWindowSurface = riff_CreateWindowSurface,
    .pWindowPosChanged = riff_WindowPosChanged,
};

NTSTATUS __wine_unix_lib_init(void)
{
    const char *where = getenv( "RIFFSCREEN" );
    char path[560];
    int fd;

    if (!where || strlen( where ) >= sizeof(folder)) return STATUS_UNSUCCESSFUL;  /* there is none: Wine does without */
    strcpy( folder, where );
    snprintf( path, sizeof(path), "%s/table", folder );
    if ((fd = open( path, O_RDWR | O_CLOEXEC )) < 0) return STATUS_UNSUCCESSFUL;
    screen = mmap( NULL, sizeof(*screen), PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0 );
    close( fd );
    if (screen == MAP_FAILED || screen->magic != RIFF_SCREEN_MAGIC) return STATUS_UNSUCCESSFUL;
    __wine_set_user_driver( &riff_funcs, WINE_GDI_DRIVER_VERSION );
    return STATUS_SUCCESS;
}
