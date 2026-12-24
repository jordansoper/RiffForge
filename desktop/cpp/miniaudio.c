/* The implementation of miniaudio, with stb_vorbis for Ogg files: its declarations first and its code last. */
#define STB_VORBIS_HEADER_ONLY
#include "third_party/stb_vorbis.c"
#define MA_NO_ENCODING
#define MA_NO_GENERATION
#define MA_NO_ENGINE
#define MA_NO_NODE_GRAPH
#define MINIAUDIO_IMPLEMENTATION
#include "third_party/miniaudio.h"
#undef STB_VORBIS_HEADER_ONLY
#include "third_party/stb_vorbis.c"
