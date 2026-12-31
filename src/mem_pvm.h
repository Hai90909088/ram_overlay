#ifndef MEM_PVM_H
#define MEM_PVM_H

#include <stdint.h>
#include <sys/types.h>

// KPM (KernelPatch Module) Stealth Engine Detection & Status
int kpm_is_available(void);
const char *kpm_status_string(void);

// Doc/ghi 1 vung lien tuc qua KPM Kernel stealth (neu kha dung) hoac user space syscall process_vm_readv/writev.
ssize_t mem_read_pvm(pid_t pid, uint64_t addr, void *buf, size_t len);
ssize_t mem_write_pvm(pid_t pid, uint64_t addr, const void *buf, size_t len);

// Doc hang loat N dia chi RIENG LE, gop nhieu dia chi vao 1 syscall qua
// iovec array (batch toi da IOV_BATCH dia chi/syscall) -- toi uu cho
// rescan: 20000 candidate ~ 80 syscall thay vi 20000.
//
// Neu 1 batch that bai MOT PHAN (vd co dia chi da bi unmap giua chung),
// tu dong fallback doc TUNG CAI qua /proc/pid/mem (fallback_fd, da mo
// san) CHI CHO BATCH DO, dam bao khong bo sot candidate con hop le dung
// sau dia chi loi trong cung batch.
//
// ok[i] = 1 neu doc duoc addrs[i], 0 neu khong (dia chi khong con hop le).
int mem_batch_read(pid_t pid, int fallback_fd,
                    const uint64_t *addrs, size_t len_each,
                    unsigned char *out, int *ok, size_t count);

int mem_batch_read_mixed(pid_t pid, int fallback_fd,
                         const uint64_t *addrs, const size_t *lens,
                         unsigned char *out16, int *ok, size_t count);

#endif
