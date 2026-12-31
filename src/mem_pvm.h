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

// Doc/ghi 1 vung lien tuc qua KPM Kernel stealth (neu kha dung) hoac PVM /proc/pid/mem fallback.
ssize_t mem_read_pvm(pid_t pid, uint64_t addr, void *buf, size_t len);
ssize_t mem_write_pvm(pid_t pid, uint64_t addr, const void *buf, size_t len);

// Doc hang loat N dia chi RIENG LE:
// - Khi KPM kha dung: dong goi vao HMKPM_MAGIC_READ_BATCH (toi da 2048-4096 muc / 1 syscall)
// - Khi khong co KPM: process_vm_readv (IOV_BATCH) + /proc/pid/mem fallback
// ok[i] = 1 neu doc duoc addrs[i], 0 neu khong.
int mem_batch_read(pid_t pid, int fallback_fd,
                    const uint64_t *addrs, size_t len_each,
                    unsigned char *out, int *ok, size_t count);

int mem_batch_read_mixed(pid_t pid, int fallback_fd,
                         const uint64_t *addrs, const size_t *lens,
                         unsigned char *out16, int *ok, size_t count);

// Doc hang loat N span kich thuoc lon (vd 256 KB/span cho scanner) qua HMKPM_MAGIC_READ_BATCH.
// Tra ve 0 neu KPM xu ly xong (got_lens[i] == lens[i] hoac 0 neu unmapped/fault), -1 neu KPM khong kha dung.
int mem_batch_read_spans(pid_t pid,
                         const uint64_t *addrs, const size_t *lens,
                         unsigned char *const *dsts, size_t *got_lens,
                         size_t count);

#endif
