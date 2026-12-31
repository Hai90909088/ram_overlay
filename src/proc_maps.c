#include "proc_maps.h"
#include "mem_pvm.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <inttypes.h>

static int load_from_kpm_vmas(int pid, MemMap *out) {
    struct hmkpm_vma_entry *vmas = NULL;
    size_t nv = 0;
    if (kpm_enum_vmas((pid_t)pid, 0, &vmas, &nv) != 0) {
        return -1;
    }

    out->count = 0;
    out->capacity = nv ? nv : 64;
    out->regions = malloc(sizeof(MemRegion) * out->capacity);
    if (!out->regions) {
        free(vmas);
        out->capacity = 0;
        return -1;
    }

    for (size_t i = 0; i < nv; i++) {
        const struct hmkpm_vma_entry *v = &vmas[i];
        if (v->end_va <= v->start_va) continue;
        MemRegion r;
        memset(&r, 0, sizeof(r));
        r.start = v->start_va;
        r.end = v->end_va;
        r.offset = v->file_offset;
        r.perms[0] = (v->flags & HMKPM_VMA_FLAG_READ) ? 'r' : '-';
        r.perms[1] = (v->flags & HMKPM_VMA_FLAG_WRITE) ? 'w' : '-';
        r.perms[2] = (v->flags & HMKPM_VMA_FLAG_EXEC) ? 'x' : '-';
        r.perms[3] = (v->flags & HMKPM_VMA_FLAG_SHARED) ? 's' : 'p';
        r.perms[4] = '\0';
        if (v->name[0] != '\0') {
            snprintf(r.pathname, sizeof(r.pathname), "%s", v->name);
        }
        out->regions[out->count++] = r;
    }

    free(vmas);
    return 0;
}

static int load_from_kpm_regions(int pid, MemMap *out) {
    struct hmkpm_region_entry *regs = NULL;
    size_t nr = 0;
    if (kpm_enum_regions((pid_t)pid, 0, 0, 0, &regs, &nr) != 0) {
        return -1;
    }

    out->count = 0;
    out->capacity = nr ? nr : 64;
    out->regions = malloc(sizeof(MemRegion) * out->capacity);
    if (!out->regions) {
        free(regs);
        out->capacity = 0;
        return -1;
    }

    for (size_t i = 0; i < nr; i++) {
        const struct hmkpm_region_entry *e = &regs[i];
        if (e->size == 0) continue;
        MemRegion r;
        memset(&r, 0, sizeof(r));
        r.start = e->start_va;
        r.end = e->start_va + e->size;
        r.perms[0] = (e->flags & HMKPM_REGION_FLAG_READ) ? 'r' : '-';
        r.perms[1] = (e->flags & HMKPM_REGION_FLAG_WRITE) ? 'w' : '-';
        r.perms[2] = (e->flags & HMKPM_REGION_FLAG_EXEC) ? 'x' : '-';
        r.perms[3] = 'p';
        r.perms[4] = '\0';
        out->regions[out->count++] = r;
    }

    free(regs);
    return 0;
}

static int load_from_proc_maps(int pid, MemMap *out) {
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/maps", pid);

    FILE *f = fopen(path, "r");
    if (!f) {
        perror("fopen /proc/pid/maps");
        return -1;
    }

    out->count = 0;
    out->capacity = 256;
    out->regions = malloc(sizeof(MemRegion) * out->capacity);
    if (!out->regions) {
        fclose(f);
        return -1;
    }

    char line[1024];
    while (fgets(line, sizeof(line), f)) {
        MemRegion r;
        memset(&r, 0, sizeof(r));

        int matched = sscanf(line,
            "%" SCNx64 "-%" SCNx64 " %4s %" SCNx64 " %11s %lu %255[^\n]",
            &r.start, &r.end, r.perms, &r.offset, r.dev, &r.inode, r.pathname);

        if (matched < 6) continue;

        if (out->count == out->capacity) {
            out->capacity *= 2;
            MemRegion *tmp = realloc(out->regions, sizeof(MemRegion) * out->capacity);
            if (!tmp) {
                fclose(f);
                free(out->regions);
                out->regions = NULL;
                out->count = out->capacity = 0;
                return -1;
            }
            out->regions = tmp;
        }
        out->regions[out->count++] = r;
    }

    fclose(f);
    return 0;
}

int mem_map_load(int pid, MemMap *out) {
    out->regions = NULL;
    out->count = 0;
    out->capacity = 0;

    if (!kpm_is_available()) return -1;
    if (load_from_kpm_vmas(pid, out) == 0) return 0;
    if (load_from_kpm_regions(pid, out) == 0) return 0;
    return -1;
}

int mem_map_load_named(int pid, MemMap *out) {
    out->regions = NULL;
    out->count = 0;
    out->capacity = 0;

    if (kpm_is_available() && load_from_kpm_vmas(pid, out) == 0) {
        return 0;
    }
    return load_from_proc_maps(pid, out);
}

void mem_map_free(MemMap *map) {
    free(map->regions);
    map->regions = NULL;
    map->count = map->capacity = 0;
}

void mem_map_print(const MemMap *map) {
    for (size_t i = 0; i < map->count; i++) {
        const MemRegion *r = &map->regions[i];
        printf("%012" PRIx64 "-%012" PRIx64 " %s %8" PRIu64 "KB  %s\n",
               r->start, r->end, r->perms,
               (r->end - r->start) / 1024,
               r->pathname[0] ? r->pathname : "[anon]");
    }
}
