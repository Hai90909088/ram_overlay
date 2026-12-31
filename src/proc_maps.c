#include "proc_maps.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <inttypes.h>

int mem_map_load(int pid, MemMap *out) {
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

        // Dinh dang 1 dong /proc/pid/maps:
        // start-end perms offset dev inode pathname(optional)
        int matched = sscanf(line,
            "%" SCNx64 "-%" SCNx64 " %4s %" SCNx64 " %11s %lu %255[^\n]",
            &r.start, &r.end, r.perms, &r.offset, r.dev, &r.inode, r.pathname);

        if (matched < 6) continue; // pathname co the vang mat (anon mapping)

        if (out->count == out->capacity) {
            out->capacity *= 2;
            MemRegion *tmp = realloc(out->regions, sizeof(MemRegion) * out->capacity);
            if (!tmp) { fclose(f); return -1; }
            out->regions = tmp;
        }
        out->regions[out->count++] = r;
    }

    fclose(f);
    return 0;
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
