#ifndef CLIENT_H
#define CLIENT_H

// Gui 1 dong lenh (vd "scan i32 100") toi daemon cua pid nay va IN
// PHAN HOI RA STDOUT. Tu dong khoi dong daemon (double-fork) neu chua
// chay. Tra 0 neu gui/nhan thanh cong, -1 neu loi ket noi.
int client_send_command(int pid, const char *command_line);
int client_send_existing_command(int pid, const char *opt_token, const char *command_line);

#endif
