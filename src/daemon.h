#ifndef DAEMON_H
#define DAEMON_H

#include <stddef.h>

// Chay vong lap server cho pid nay (block mai mai). Dung ben trong tien
// trinh da duoc daemonize (goi qua daemon_ensure_running), khong tu goi
// truc tiep tu client.
void daemon_run(int pid);

// Dam bao daemon cho pid nay dang chay -- neu chua, tu daemonize (double
// fork) va khoi dong. Tra 0 neu da/vua chay OK, -1 neu loi khoi dong,
// -2 neu pid muc tieu KHONG TON TAI (chua chay/da thoat) -- khong tao
// daemon "treo" cho 1 pid da chet, tranh bi PID reuse boi tien trinh
// khac gay nham lan ve sau.
int daemon_ensure_running(int pid);

// Gui tin hieu dung cho daemon dang chay. Tra 0 neu OK, -1 neu khong co
// daemon nao dang chay cho pid nay.
int daemon_stop(int pid);

// Kiem tra daemon co dang chay va phan hoi khong (thu connect() that).
int daemon_is_running(int pid);

// Doc token xac thuc hien tai cua daemon (tu file rieng cua Termux).
// Tra 0 neu doc duoc (out se chua token, can buffer >= 33 byte), -1
// neu chua co daemon nao/chua co token.
int daemon_get_token(int pid, char *out, size_t outsz);

#endif
