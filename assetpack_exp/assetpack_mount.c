#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>

/*
 * libassetpack_mount.so
 * Montaje virtual zero-copy estilo OBB/Asset Pack para procesos en userspace (sin root).
 * Intercepta el acceso a ASSETPACK_VPATH y lo redirige al rango [offset, offset+size)
 * dentro de ASSETPACK_FILE, soportando mmap(), read(), pread(), lseek(), fstat(),
 * stat(), access(), dup()/dup2(), fopen(), fseek(), ftell().
 */

#define MAX_TRACKED_FD 4096

static char g_vpath[512] = {0};
static char g_pakfile[512] = {0};
static off_t g_base_offset = 0;
static off_t g_asset_size = 0;
static int g_enabled = 0;
static uint8_t g_tracked[MAX_TRACKED_FD] = {0};

static int (*real_open)(const char *, int, ...) = NULL;
static int (*real_openat)(int, const char *, int, ...) = NULL;
static int (*real_close)(int) = NULL;
static int (*real_dup)(int) = NULL;
static int (*real_dup2)(int, int) = NULL;
static int (*real_dup3)(int, int, int) = NULL;
static int (*real_fcntl)(int, int, ...) = NULL;
static int (*real_access)(const char *, int) = NULL;
static int (*real_stat)(const char *, struct stat *) = NULL;
static int (*real_lstat)(const char *, struct stat *) = NULL;
static int (*real_fstat)(int, struct stat *) = NULL;
static int (*real_fstatat)(int, const char *, struct stat *, int) = NULL;
static off_t (*real_lseek)(int, off_t, int) = NULL;
static ssize_t (*real_read)(int, void *, size_t) = NULL;
static ssize_t (*real_pread)(int, void *, size_t, off_t) = NULL;
static void *(*real_mmap)(void *, size_t, int, int, int, off_t) = NULL;
static FILE *(*real_fopen)(const char *, const char *) = NULL;
static int (*real_fseek)(FILE *, long, int) = NULL;
static int (*real_fseeko)(FILE *, off_t, int) = NULL;
static long (*real_ftell)(FILE *) = NULL;
static off_t (*real_ftello)(FILE *) = NULL;

__attribute__((constructor))
static void assetpack_init(void) {
    real_open    = dlsym(RTLD_NEXT, "open");
    real_openat  = dlsym(RTLD_NEXT, "openat");
    real_close   = dlsym(RTLD_NEXT, "close");
    real_dup     = dlsym(RTLD_NEXT, "dup");
    real_dup2    = dlsym(RTLD_NEXT, "dup2");
    real_dup3    = dlsym(RTLD_NEXT, "dup3");
    real_fcntl   = dlsym(RTLD_NEXT, "fcntl");
    real_access  = dlsym(RTLD_NEXT, "access");
    real_stat    = dlsym(RTLD_NEXT, "stat");
    real_lstat   = dlsym(RTLD_NEXT, "lstat");
    real_fstat   = dlsym(RTLD_NEXT, "fstat");
    real_fstatat = dlsym(RTLD_NEXT, "fstatat");
    real_lseek   = dlsym(RTLD_NEXT, "lseek");
    real_read    = dlsym(RTLD_NEXT, "read");
    real_pread   = dlsym(RTLD_NEXT, "pread");
    real_mmap    = dlsym(RTLD_NEXT, "mmap");
    real_fopen   = dlsym(RTLD_NEXT, "fopen");
    real_fseek   = dlsym(RTLD_NEXT, "fseek");
    real_fseeko  = dlsym(RTLD_NEXT, "fseeko");
    real_ftell   = dlsym(RTLD_NEXT, "ftell");
    real_ftello  = dlsym(RTLD_NEXT, "ftello");

    const char *vp  = getenv("ASSETPACK_VPATH");
    const char *pf  = getenv("ASSETPACK_FILE");
    const char *off = getenv("ASSETPACK_OFFSET");
    const char *sz  = getenv("ASSETPACK_SIZE");

    if (vp && pf && off && sz && vp[0] && pf[0]) {
        strncpy(g_vpath, vp, sizeof(g_vpath) - 1);
        strncpy(g_pakfile, pf, sizeof(g_pakfile) - 1);
        g_base_offset = (off_t)strtoll(off, NULL, 10);
        g_asset_size  = (off_t)strtoll(sz, NULL, 10);
        if (g_base_offset >= 0 && g_asset_size > 0) {
            g_enabled = 1;
        }
    }
}

static inline int is_vpath(const char *path) {
    return g_enabled && path && strcmp(path, g_vpath) == 0;
}

static inline int is_tracked(int fd) {
    if (!g_enabled || fd < 0 || fd >= MAX_TRACKED_FD) return 0;
    return __atomic_load_n(&g_tracked[fd], __ATOMIC_ACQUIRE) != 0;
}

static inline void track_fd(int fd) {
    if (fd >= 0 && fd < MAX_TRACKED_FD) {
        __atomic_store_n(&g_tracked[fd], 1, __ATOMIC_RELEASE);
    }
}

static inline void untrack_fd(int fd) {
    if (fd >= 0 && fd < MAX_TRACKED_FD) {
        __atomic_store_n(&g_tracked[fd], 0, __ATOMIC_RELEASE);
    }
}

int open(const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if (flags & O_CREAT) {
        va_list ap;
        va_start(ap, flags);
        mode = (mode_t)va_arg(ap, int);
        va_end(ap);
    }
    if (!real_open) real_open = dlsym(RTLD_NEXT, "open");
    if (!real_lseek) real_lseek = dlsym(RTLD_NEXT, "lseek");
    if (is_vpath(pathname)) {
        int oflags = O_RDONLY | (flags & O_CLOEXEC);
        int fd = real_open(g_pakfile, oflags);
        if (fd >= 0) {
            track_fd(fd);
            real_lseek(fd, g_base_offset, SEEK_SET);
        }
        return fd;
    }
    int fd = real_open(pathname, flags, mode);
    if (fd >= 0) untrack_fd(fd);
    return fd;
}

int openat(int dirfd, const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if (flags & O_CREAT) {
        va_list ap;
        va_start(ap, flags);
        mode = (mode_t)va_arg(ap, int);
        va_end(ap);
    }
    if (!real_openat) real_openat = dlsym(RTLD_NEXT, "openat");
    if (!real_lseek) real_lseek = dlsym(RTLD_NEXT, "lseek");
    if (is_vpath(pathname)) {
        int oflags = O_RDONLY | (flags & O_CLOEXEC);
        int fd = real_openat(AT_FDCWD, g_pakfile, oflags);
        if (fd >= 0) {
            track_fd(fd);
            real_lseek(fd, g_base_offset, SEEK_SET);
        }
        return fd;
    }
    int fd = real_openat(dirfd, pathname, flags, mode);
    if (fd >= 0) untrack_fd(fd);
    return fd;
}

FILE *fopen(const char *pathname, const char *mode) {
    if (!real_fopen) real_fopen = dlsym(RTLD_NEXT, "fopen");
    if (!real_open) real_open = dlsym(RTLD_NEXT, "open");
    if (!real_lseek) real_lseek = dlsym(RTLD_NEXT, "lseek");
    if (!real_close) real_close = dlsym(RTLD_NEXT, "close");
    if (is_vpath(pathname)) {
        int fd = real_open(g_pakfile, O_RDONLY);
        if (fd < 0) return NULL;
        track_fd(fd);
        real_lseek(fd, g_base_offset, SEEK_SET);
        FILE *fp = fdopen(fd, "rb");
        if (!fp) {
            untrack_fd(fd);
            real_close(fd);
        }
        return fp;
    }
    return real_fopen(pathname, mode);
}

int close(int fd) {
    if (!real_close) real_close = dlsym(RTLD_NEXT, "close");
    untrack_fd(fd);
    return real_close(fd);
}

int dup(int oldfd) {
    if (!real_dup) real_dup = dlsym(RTLD_NEXT, "dup");
    int newfd = real_dup(oldfd);
    if (newfd >= 0) {
        if (is_tracked(oldfd)) track_fd(newfd);
        else untrack_fd(newfd);
    }
    return newfd;
}

int dup2(int oldfd, int newfd) {
    if (!real_dup2) real_dup2 = dlsym(RTLD_NEXT, "dup2");
    int res = real_dup2(oldfd, newfd);
    if (res >= 0) {
        if (is_tracked(oldfd)) track_fd(res);
        else untrack_fd(res);
    }
    return res;
}

int dup3(int oldfd, int newfd, int flags) {
    if (!real_dup3) real_dup3 = dlsym(RTLD_NEXT, "dup3");
    int res = real_dup3(oldfd, newfd, flags);
    if (res >= 0) {
        if (is_tracked(oldfd)) track_fd(res);
        else untrack_fd(res);
    }
    return res;
}

int fcntl(int fd, int cmd, ...) {
    if (!real_fcntl) real_fcntl = dlsym(RTLD_NEXT, "fcntl");
    va_list ap;
    va_start(ap, cmd);
    uintptr_t arg = va_arg(ap, uintptr_t);
    va_end(ap);
    int res = real_fcntl(fd, cmd, arg);
    if (res >= 0 && (cmd == F_DUPFD
#ifdef F_DUPFD_CLOEXEC
        || cmd == F_DUPFD_CLOEXEC
#endif
    )) {
        if (is_tracked(fd)) track_fd(res);
        else untrack_fd(res);
    }
    return res;
}

int access(const char *pathname, int mode) {
    if (!real_access) real_access = dlsym(RTLD_NEXT, "access");
    if (is_vpath(pathname)) {
        if (mode & W_OK) {
            errno = EACCES;
            return -1;
        }
        return real_access(g_pakfile, mode);
    }
    return real_access(pathname, mode);
}

int stat(const char *pathname, struct stat *statbuf) {
    if (!real_stat) real_stat = dlsym(RTLD_NEXT, "stat");
    if (is_vpath(pathname)) {
        int rc = real_stat(g_pakfile, statbuf);
        if (rc == 0) statbuf->st_size = g_asset_size;
        return rc;
    }
    return real_stat(pathname, statbuf);
}

int lstat(const char *pathname, struct stat *statbuf) {
    if (!real_lstat) real_lstat = dlsym(RTLD_NEXT, "lstat");
    if (is_vpath(pathname)) {
        int rc = real_lstat(g_pakfile, statbuf);
        if (rc == 0) statbuf->st_size = g_asset_size;
        return rc;
    }
    return real_lstat(pathname, statbuf);
}

int fstat(int fd, struct stat *statbuf) {
    if (!real_fstat) real_fstat = dlsym(RTLD_NEXT, "fstat");
    int rc = real_fstat(fd, statbuf);
    if (rc == 0 && is_tracked(fd)) {
        statbuf->st_size = g_asset_size;
    }
    return rc;
}

int fstatat(int dirfd, const char *pathname, struct stat *statbuf, int flags) {
    if (!real_fstatat) real_fstatat = dlsym(RTLD_NEXT, "fstatat");
    if (is_vpath(pathname)) {
        int rc = real_fstatat(AT_FDCWD, g_pakfile, statbuf, flags);
        if (rc == 0) statbuf->st_size = g_asset_size;
        return rc;
    }
    return real_fstatat(dirfd, pathname, statbuf, flags);
}

off_t lseek(int fd, off_t offset, int whence) {
    if (!real_lseek) real_lseek = dlsym(RTLD_NEXT, "lseek");
    if (!is_tracked(fd)) return real_lseek(fd, offset, whence);
    off_t target = 0;
    if (whence == SEEK_SET) {
        if (offset < 0) { errno = EINVAL; return (off_t)-1; }
        target = g_base_offset + offset;
    } else if (whence == SEEK_END) {
        target = g_base_offset + g_asset_size + offset;
    } else if (whence == SEEK_CUR) {
        off_t cur = real_lseek(fd, 0, SEEK_CUR);
        if (cur == (off_t)-1) return (off_t)-1;
        target = cur + offset;
    } else {
        errno = EINVAL;
        return (off_t)-1;
    }
    if (target < g_base_offset) {
        errno = EINVAL;
        return (off_t)-1;
    }
    off_t res = real_lseek(fd, target, SEEK_SET);
    if (res == (off_t)-1) return (off_t)-1;
    return res - g_base_offset;
}

ssize_t read(int fd, void *buf, size_t count) {
    if (!real_read) real_read = dlsym(RTLD_NEXT, "read");
    if (!real_lseek) real_lseek = dlsym(RTLD_NEXT, "lseek");
    if (!is_tracked(fd)) return real_read(fd, buf, count);
    off_t cur = real_lseek(fd, 0, SEEK_CUR);
    if (cur == (off_t)-1) return -1;
    if (cur < g_base_offset) {
        cur = real_lseek(fd, g_base_offset, SEEK_SET);
        if (cur == (off_t)-1) return -1;
    }
    off_t end = g_base_offset + g_asset_size;
    if (cur >= end) return 0;
    off_t rem = end - cur;
    if ((off_t)count > rem) count = (size_t)rem;
    return real_read(fd, buf, count);
}

ssize_t pread(int fd, void *buf, size_t count, off_t offset) {
    if (!real_pread) real_pread = dlsym(RTLD_NEXT, "pread");
    if (!is_tracked(fd)) return real_pread(fd, buf, count, offset);
    if (offset < 0) { errno = EINVAL; return -1; }
    if (offset >= g_asset_size) return 0;
    off_t rem = g_asset_size - offset;
    if ((off_t)count > rem) count = (size_t)rem;
    return real_pread(fd, buf, count, g_base_offset + offset);
}

void *mmap(void *addr, size_t length, int prot, int flags, int fd, off_t offset) {
    if (!real_mmap) real_mmap = dlsym(RTLD_NEXT, "mmap");
    if (is_tracked(fd)) {
        if (offset < 0) { errno = EINVAL; return MAP_FAILED; }
        return real_mmap(addr, length, prot, flags, fd, g_base_offset + offset);
    }
    return real_mmap(addr, length, prot, flags, fd, offset);
}

int fseeko(FILE *stream, off_t offset, int whence) {
    if (!real_fseeko) real_fseeko = dlsym(RTLD_NEXT, "fseeko");
    int fd = stream ? fileno(stream) : -1;
    if (!is_tracked(fd)) return real_fseeko(stream, offset, whence);
    if (whence == SEEK_SET) {
        if (offset < 0) { errno = EINVAL; return -1; }
        return real_fseeko(stream, g_base_offset + offset, SEEK_SET);
    } else if (whence == SEEK_END) {
        off_t target = g_base_offset + g_asset_size + offset;
        if (target < g_base_offset) { errno = EINVAL; return -1; }
        return real_fseeko(stream, target, SEEK_SET);
    }
    return real_fseeko(stream, offset, whence);
}

int fseek(FILE *stream, long offset, int whence) {
    if (!real_fseek) real_fseek = dlsym(RTLD_NEXT, "fseek");
    int fd = stream ? fileno(stream) : -1;
    if (!is_tracked(fd)) return real_fseek(stream, offset, whence);
    return fseeko(stream, (off_t)offset, whence);
}

off_t ftello(FILE *stream) {
    if (!real_ftello) real_ftello = dlsym(RTLD_NEXT, "ftello");
    off_t pos = real_ftello(stream);
    int fd = stream ? fileno(stream) : -1;
    if (pos >= 0 && is_tracked(fd)) return pos - g_base_offset;
    return pos;
}

long ftell(FILE *stream) {
    if (!real_ftell) real_ftell = dlsym(RTLD_NEXT, "ftell");
    off_t pos = ftello(stream);
    return (long)pos;
}
