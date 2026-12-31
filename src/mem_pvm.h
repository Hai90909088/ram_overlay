#ifndef MEM_PVM_H
#define MEM_PVM_H

#include <stdint.h>
#include <sys/types.h>
#include "hmkpm_uapi.h"

// KPM (HuntMemory-KPM / KernelPatch Module) Engine Detection & Capabilities
int kpm_is_available(void);
int kpm_can_write(void);
int kpm_has_feature(uint64_t feature_bit);
const struct hmkpm_version_info *kpm_get_info(void);
const char *kpm_status_string(void);
long kpm_raw_syscall(uint64_t magic, void *user_buf, size_t total_len);

// Doc/ghi 1 vung lien tuc CHI QUA KPM Kernel (Syscall 148). Tra ve -1 neu chua nap KPM.
ssize_t mem_read_pvm(pid_t pid, uint64_t addr, void *buf, size_t len);
ssize_t mem_write_pvm(pid_t pid, uint64_t addr, const void *buf, size_t len);

// Doc hang loat N dia chi RIENG LE chi qua HMKPM_MAGIC_READ_BATCH.
// Tham so fallback_fd duoc giu lai de tuong thich chu ky ham (khong su dung).
// Tra ve 0 neu KPM xu ly thanh cong, -1 neu KPM chua nap hoac loi.
int mem_batch_read(pid_t pid, int fallback_fd,
                    const uint64_t *addrs, size_t len_each,
                    unsigned char *out, int *ok, size_t count);

int mem_batch_read_mixed(pid_t pid, int fallback_fd,
                         const uint64_t *addrs, const size_t *lens,
                         unsigned char *out16, int *ok, size_t count);

// Ghi hang loat N dia chi RIENG LE qua HMKPM_MAGIC_WRITE_BATCH (fallback tung dia chi qua HMKPM_MAGIC_WRITE neu kernel khong ho tro WRITE_BATCH).
// Tra ve 0 neu thuc hien xong (ok[i]=1 neu ghi du bytes), -1 neu KPM khong co quyen ghi.
int mem_write_batch(pid_t pid,
                    const uint64_t *addrs, const size_t *lens,
                    const unsigned char *in16, int *ok, size_t count);

// Doc hang loat N span kich thuoc lon (vd 256 KB/span cho scanner) qua HMKPM_MAGIC_READ_BATCH.
// Tra ve 0 neu KPM xu ly xong (got_lens[i] == lens[i] hoac 0 neu unmapped/fault), -1 neu KPM khong kha dung.
int mem_batch_read_spans(pid_t pid,
                         const uint64_t *addrs, const size_t *lens,
                         unsigned char *const *dsts, size_t *got_lens,
                         size_t count);

// Liet ke VMA (gom ten .so / [heap] / [stack] / [anon:...]) trong kernel qua HMKPM_MAGIC_ENUM_VMAS.
// Nguoi goi phai free(*out_entries) sau khi dung. Tra ve 0 neu thanh cong, -1 neu khong ho tro/loi.
int kpm_enum_vmas(pid_t pid, uint32_t vma_flags,
                  struct hmkpm_vma_entry **out_entries, size_t *out_count);

// Liet ke cac dai trang vat ly dang hien dien (PGD->PTE) qua HMKPM_MAGIC_ENUM_REGIONS.
// Nguoi goi phai free(*out_entries) sau khi dung. Tra ve 0 neu thanh cong, -1 neu khong ho tro/loi.
int kpm_enum_regions(pid_t pid, uint64_t start_va, uint64_t end_va, uint32_t enum_flags,
                     struct hmkpm_region_entry **out_entries, size_t *out_count);

// Bat che do an danh /proc fsnotify trong KPM cho caller UID (HMKPM_MAGIC_FSNOTIFY_CTL).
// Tra ve 0 neu KPM ho tro va da bat thanh cong, -1 neu khong ho tro (VD kernel < 5.10).
int kpm_fsnotify_enable_uid(uint32_t uid);

// Kiem tra trang thai fsnotify filter hien tai trong KPM.
int kpm_fsnotify_is_active(void);

#endif
