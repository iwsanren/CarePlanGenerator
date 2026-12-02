/** One line of a comparison: in both texts, only in the newer one, or only in the older one. */
export interface DiffLine {
    kind: 'same' | 'added' | 'removed'
    text: string
}

/** The result of comparing: the lines in reading order, or "too long" when the texts are too different and long. */
export type DiffResult = { lines: DiffLine[]; tooLong: false } | { lines: []; tooLong: true }

/** What is left to compare after the common start and end are taken off may be at most this many lines per text. */
export const MAX_COMPARED_LINES = 2000

// The characters Java's \R matches besides CRLF: LF, VT, FF, CR, NEL, LS, PS. Built from their numbers so that no
// invisible character sits in the source.
const SINGLE_BREAKS = [0x0a, 0x0b, 0x0c, 0x0d, 0x85, 0x2028, 0x2029].map((code) => String.fromCharCode(code)).join('')

/** Lines split like the backend does (\R in Java), so that a finding's line number points at the same line. */
export const LINE_BREAK = new RegExp(`\\r\\n|[${SINGLE_BREAKS}]`)

/**
 * Compares two texts line by line, the way `diff` does: the longest common subsequence of lines stays, the rest is
 * removed (only in `older`) or added (only in `newer`). Where a block was replaced, the removed lines come first.
 *
 * Both texts are split into lines; the common beginning and ending are kept as they are (the usual case is a few
 * changed lines in a long text); the middle is compared with a table of (n+1) x (m+1) numbers, which is why each
 * side of the middle is limited to MAX_COMPARED_LINES: a text of 5,000 lines against another one would need 25
 * million cells. Beyond the limit the answer is `tooLong` and nothing is compared.
 */
export function diffLines(older: string, newer: string): DiffResult {
    const a = older.split(LINE_BREAK)
    const b = newer.split(LINE_BREAK)

    let start = 0
    while (start < a.length && start < b.length && a[start] === b[start]) start++
    let endA = a.length
    let endB = b.length
    while (endA > start && endB > start && a[endA - 1] === b[endB - 1]) {
        endA--
        endB--
    }
    const midA = a.slice(start, endA)
    const midB = b.slice(start, endB)
    if (midA.length > MAX_COMPARED_LINES || midB.length > MAX_COMPARED_LINES) {
        return { lines: [], tooLong: true }
    }

    const lines: DiffLine[] = a.slice(0, start).map((text): DiffLine => ({ kind: 'same', text }))
    lines.push(...middle(midA, midB))
    lines.push(...a.slice(endA).map((text): DiffLine => ({ kind: 'same', text })))
    return { lines, tooLong: false }
}

/** The changes between two blocks that have nothing in common at either end. */
function middle(a: string[], b: string[]): DiffLine[] {
    // common[i][j]: how many lines the rest of a (from i) and the rest of b (from j) have in common
    const width = b.length + 1
    const common = new Uint32Array((a.length + 1) * width)
    for (let i = a.length - 1; i >= 0; i--) {
        for (let j = b.length - 1; j >= 0; j--) {
            common[i * width + j] = a[i] === b[j]
                ? common[(i + 1) * width + j + 1] + 1
                : Math.max(common[(i + 1) * width + j], common[i * width + j + 1])
        }
    }

    const out: DiffLine[] = []
    let i = 0
    let j = 0
    while (i < a.length && j < b.length) {
        if (a[i] === b[j]) {
            out.push({ kind: 'same', text: a[i] })
            i++
            j++
        } else if (common[(i + 1) * width + j] >= common[i * width + j + 1]) {
            out.push({ kind: 'removed', text: a[i++] })
        } else {
            out.push({ kind: 'added', text: b[j++] })
        }
    }
    while (i < a.length) out.push({ kind: 'removed', text: a[i++] })
    while (j < b.length) out.push({ kind: 'added', text: b[j++] })
    return out
}
