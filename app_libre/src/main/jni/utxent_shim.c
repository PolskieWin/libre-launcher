#include <stddef.h>

__attribute__((visibility("default"), used)) void setutxent(void) {}
__attribute__((visibility("default"), used)) void* getutxent(void) { return NULL; }
__attribute__((visibility("default"), used)) void endutxent(void) {}
