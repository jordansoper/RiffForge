/* Wine's end of the screen that RiffForge shows. The rest is in riff.c. LGPL 2.1 or later, as Wine is. */
#include <stdarg.h>
#include "windef.h"
#include "winbase.h"
#include "wine/unixlib.h"

BOOL WINAPI DllMain( HINSTANCE inst, DWORD reason, LPVOID reserved )
{
    if (reason != DLL_PROCESS_ATTACH) return TRUE;
    DisableThreadLibraryCalls( inst );
    return !__wine_init_unix_call();
}
