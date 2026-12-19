#pragma once
#include <cstdio>
#include <cstdarg>
enum { ANDROID_LOG_DEFAULT=1, ANDROID_LOG_VERBOSE=2, ANDROID_LOG_DEBUG, ANDROID_LOG_INFO, ANDROID_LOG_WARN, ANDROID_LOG_ERROR, ANDROID_LOG_FATAL };
static inline int __android_log_print(int, const char*, const char* f, ...) { va_list a; va_start(a,f); vfprintf(stderr,f,a); va_end(a); fputc('\n',stderr); return 0; }
static inline int __android_log_write(int, const char*, const char* t) { fputs(t, stderr); return 0; }
static inline int __android_log_is_loggable(int p, const char*, int) { return p >= ANDROID_LOG_INFO; }
