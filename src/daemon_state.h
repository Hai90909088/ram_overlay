#ifndef DAEMON_STATE_H
#define DAEMON_STATE_H

#include "scanner.h"
#include "speed_ctrl.h"

#define HISTORY_LEVELS 3

typedef enum { DSTATE_EMPTY, DSTATE_SNAPSHOT, DSTATE_CANDIDATES } DaemonStateKind;

typedef struct {
    DaemonStateKind kind;
    Snapshot snap;    // dung neu kind == DSTATE_SNAPSHOT
    ScanResult cands; // dung neu kind == DSTATE_CANDIDATES
} SavedState;

// Toan bo scan state cua 1 target pid, song trong RAM cua daemon --
// khong con file .bin/.h1../h5 nao nua, nen khong con kieu bug "undo
// swap nham dinh dang file" tung xay ra truoc day.
typedef struct {
    DaemonStateKind kind;
    Snapshot snap;
    ScanResult cands;
    SavedState history[HISTORY_LEVELS];
    int history_count;
    uint32_t region_mask;
    SpeedState speed;
} ScanState;

void state_init(ScanState *s);
void state_reset(ScanState *s); // giai phong tat ca, ve DSTATE_EMPTY

// scan <type> <value>: luu ket qua moi, day trang thai TRUOC do vao history.
void state_set_candidates(ScanState *s, ScanResult *new_cands);

// scan <type> all: chup snapshot moi, day trang thai TRUOC do vao history.
void state_set_snapshot(ScanState *s, Snapshot *new_snap);

// undo: khoi phuc 1 buoc tu history. Tra -1 neu khong co gi de undo.
int state_undo(ScanState *s);

#endif
