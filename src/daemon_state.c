#include "daemon_state.h"
#include <string.h>
#include <stdlib.h>

static void saved_state_free(SavedState *ss) {
    if (ss->kind == DSTATE_CANDIDATES) scan_result_free(&ss->cands);
    else if (ss->kind == DSTATE_SNAPSHOT) snapshot_free(&ss->snap);
    ss->kind = DSTATE_EMPTY;
}

void state_init(ScanState *s) {
    memset(s, 0, sizeof(*s));
    s->kind = DSTATE_EMPTY;
    speed_state_init(&s->speed);
}

void state_reset(ScanState *s) {
    uint32_t saved_mask = s->region_mask;
    SpeedState saved_speed = s->speed;
    if (s->kind == DSTATE_CANDIDATES) scan_result_free(&s->cands);
    else if (s->kind == DSTATE_SNAPSHOT) snapshot_free(&s->snap);
    for (int i = 0; i < s->history_count; i++) saved_state_free(&s->history[i]);
    state_init(s);
    s->region_mask = saved_mask;
    s->speed = saved_speed;
}

// Day trang thai HIEN TAI cua s (truoc khi bi thay bang trang thai moi)
// vao dau history, deep-copy de tranh alias con tro.
static void push_current_to_history(ScanState *s) {
    if (s->kind == DSTATE_EMPTY) return;

    if (s->kind == DSTATE_SNAPSHOT) {
        size_t total = 0;
        for (size_t i = 0; i < s->snap.count; i++) total += s->snap.regions[i].len;
        if (total > 32ULL * 1024 * 1024) return;
    }

    SavedState copy;
    memset(&copy, 0, sizeof(copy));
    copy.kind = s->kind;
    if (s->kind == DSTATE_CANDIDATES) {
        if (scan_result_copy(&s->cands, &copy.cands) != 0) return;
    } else {
        if (snapshot_copy(&s->snap, &copy.snap) != 0) return;
    }

    if (s->history_count == HISTORY_LEVELS) {
        saved_state_free(&s->history[HISTORY_LEVELS - 1]);
        memmove(&s->history[1], &s->history[0], sizeof(SavedState) * (HISTORY_LEVELS - 1));
    } else {
        memmove(&s->history[1], &s->history[0], sizeof(SavedState) * s->history_count);
        s->history_count++;
    }

    s->history[0] = copy;
}

void state_set_candidates(ScanState *s, ScanResult *new_cands) {
    push_current_to_history(s);
    if (s->kind == DSTATE_CANDIDATES) scan_result_free(&s->cands);
    else if (s->kind == DSTATE_SNAPSHOT) snapshot_free(&s->snap);

    s->kind = DSTATE_CANDIDATES;
    s->cands = *new_cands; // chuyen quyen so huu con tro items -- KHONG free new_cands sau khi goi ham nay
}

void state_set_snapshot(ScanState *s, Snapshot *new_snap) {
    push_current_to_history(s);
    if (s->kind == DSTATE_CANDIDATES) scan_result_free(&s->cands);
    else if (s->kind == DSTATE_SNAPSHOT) snapshot_free(&s->snap);

    s->kind = DSTATE_SNAPSHOT;
    s->snap = *new_snap; // chuyen quyen so huu
}

int state_undo(ScanState *s) {
    if (s->history_count == 0) return -1;

    if (s->kind == DSTATE_CANDIDATES) scan_result_free(&s->cands);
    else if (s->kind == DSTATE_SNAPSHOT) snapshot_free(&s->snap);

    s->kind = s->history[0].kind;
    if (s->kind == DSTATE_CANDIDATES) s->cands = s->history[0].cands;
    else s->snap = s->history[0].snap;
    // Chuyen quyen so huu tu history[0] sang state chinh -- KHONG free lai
    // o day, chi memmove phan con lai xuong (khong dung saved_state_free
    // cho slot [0] vi du lieu cua no da "chuyen nha" roi).

    memmove(&s->history[0], &s->history[1], sizeof(SavedState) * (s->history_count - 1));
    s->history_count--;
    return 0;
}
