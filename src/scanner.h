#ifndef SCANNER_H
#define SCANNER_H

#include <stdint.h>
#include <stddef.h>
#include <stdio.h>

typedef enum {
    VAL_I8, VAL_U8, VAL_I16, VAL_U16,
    VAL_I32, VAL_U32, VAL_I64, VAL_U64,
    VAL_F32, VAL_F64,
    VAL_F16,
    VAL_BIGDOUBLE,
    VAL_OBSCURED_INT,
    VAL_OBSCURED_FLOAT
} ValueType;

typedef enum {
    CMP_EXACT,      // == gia tri truyen vao
    CMP_CHANGED,    // != gia tri luu tu lan scan truoc
    CMP_UNCHANGED,  // == gia tri luu tu lan scan truoc
    CMP_INCREASED,  // > gia tri luu tu lan scan truoc
    CMP_DECREASED   // < gia tri luu tu lan scan truoc
} CompareType;

// Region bitmask flags (tuong ung voi giao dien Memory Regions)
#define REG_DEFAULT       0u
#define REG_ANON          (1u << 0)
#define REG_CPP_ALLOC     (1u << 1)
#define REG_CPP_BSS       (1u << 2)
#define REG_CPP_DATA      (1u << 3)
#define REG_JAVA_HEAP     (1u << 4)
#define REG_STACK         (1u << 5)
#define REG_ASHMEM        (1u << 6)
#define REG_NATIVE_LIBS   (1u << 7)
#define REG_FILES         (1u << 8)
#define REG_ALL           0x1FFu

typedef struct {
    uint64_t addr;
    ValueType type;
    unsigned char last_value[16]; // gia tri tai lan scan gan nhat (toi da 16 byte)
} Candidate;

typedef struct {
    Candidate *items;
    size_t count;
    size_t capacity;
    ValueType type; // kieu mac dinh / kieu dau tien
} ScanResult;

// Snapshot RAW BYTES cua toan bo vung readable+writable, dung cho
// "scan <type> all" (chua biet gia tri goc).
typedef struct {
    uint64_t start;
    uint64_t len;
    size_t stride;
    size_t nslots;
    unsigned char *bytes;
    uint8_t *valid_bits; // NULL = tat ca nslots hop le; != NULL = bitset
} SnapshotRegion;

typedef struct {
    ValueType type;
    int has_filtered;
    SnapshotRegion *regions;
    size_t count;
    size_t capacity;
} Snapshot;

size_t value_type_size(ValueType t);
const char *value_type_name(ValueType t);
int parse_type(const char *s, ValueType *out);
void parse_value(ValueType type, const char *s, unsigned char *out /* >=16 byte */);
void print_value(FILE *out, ValueType type, const unsigned char *buf);

int compare_numeric(ValueType type, const unsigned char *a, const unsigned char *b);
int write_typed_value(int pid, uint64_t addr, ValueType type, const char *val_str);

int result_push_typed(ScanResult *r, uint64_t addr, ValueType type, const unsigned char *value, size_t value_size);

// Quet nhieu type + loc theo region_mask
int scan_first_ex(int pid, const ValueType *types, size_t ntypes,
                  uint32_t region_mask, const unsigned char values[][16], ScanResult *out);

// Loc tiep cac candidate
int scan_next_str(int pid, const ScanResult *prev, CompareType cmp,
                  const char *exact_str, ScanResult *out);

// Quet an (all)
int scan_unknown_regions(int pid, ValueType type, uint32_t region_mask, Snapshot *out);
void snapshot_free(Snapshot *s);
int scan_unknown_next_filter(int pid, Snapshot *snap, CompareType cmp,
                             const unsigned char *exact_val,
                             ScanResult *out_res, size_t *out_remaining);
size_t snapshot_count_valid(const Snapshot *s);
size_t snapshot_collect_sample(const Snapshot *s, Candidate *out, size_t max_out);

// Tinh tong dung luong (bytes) cho 9 nhom region trong /proc/<pid>/maps
void regions_get_sizes(int pid, uint64_t sizes_out[9]);

void scan_result_free(ScanResult *r);
int scan_result_copy(const ScanResult *src, ScanResult *dst);
int snapshot_copy(const Snapshot *src, Snapshot *dst);
int scanner_thread_count(void);

#endif
