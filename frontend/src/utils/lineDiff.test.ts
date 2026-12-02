import { describe, expect, it } from 'vitest'
import { diffLines, LINE_BREAK, MAX_COMPARED_LINES, type DiffLine } from './lineDiff'

/** The lines of a result as "kind text" strings, easy to read in an assertion. */
function show(older: string, newer: string): string[] {
  const result = diffLines(older, newer)
  expect(result.tooLong).toBe(false)
  return result.lines.map((line: DiffLine) => `${line.kind} ${line.text}`)
}

describe('diffLines', () => {
  it('equal texts: every line is the same', () => {
    expect(show('a\nb\nc', 'a\nb\nc')).toEqual(['same a', 'same b', 'same c'])
  })

  it('two empty texts are one empty line, the same on both sides', () => {
    expect(show('', '')).toEqual(['same '])
  })

  it('a line only in the newer text is added, in its place', () => {
    expect(show('a\nc', 'a\nb\nc')).toEqual(['same a', 'added b', 'same c'])
  })

  it('a line only in the older text is removed, in its place', () => {
    expect(show('a\nb\nc', 'a\nc')).toEqual(['same a', 'removed b', 'same c'])
  })

  it('a replaced line shows the removed line first, then the added one', () => {
    expect(show('Goals\nold goal\nMonitoring', 'Goals\nnew goal\nMonitoring')).toEqual([
      'same Goals', 'removed old goal', 'added new goal', 'same Monitoring',
    ])
  })

  it('keeps the lines they have in common apart from the changed ones, wherever they are', () => {
    expect(show('x\nb\ny', 'a\nb\nz')).toEqual(['removed x', 'added a', 'same b', 'removed y', 'added z'])
  })

  it('text with nothing in common: all removed, then all added', () => {
    expect(show('a\nb', 'c\nd')).toEqual(['removed a', 'removed b', 'added c', 'added d'])
  })

  it('one side empty: everything is added, or everything is removed', () => {
    expect(show('', 'a')).toEqual(['removed ', 'added a'])
    expect(show('a', '')).toEqual(['removed a', 'added '])
  })

  it('lines are split like the backend: CRLF, CR, LF and the other Java line terminators', () => {
    for (const code of [0x0a, 0x0b, 0x0c, 0x0d, 0x85, 0x2028, 0x2029]) {
      expect(`a${String.fromCharCode(code)}b`.split(LINE_BREAK)).toEqual(['a', 'b'])
    }
    expect('a\r\nb'.split(LINE_BREAK)).toEqual(['a', 'b']) // CRLF is one break, not two
    expect('a b\tc'.split(LINE_BREAK)).toEqual(['a b\tc'])
    expect(show('a\r\nb', 'a\nb')).toEqual(['same a', 'same b'])
  })

  it('a long text with one changed line in the middle is compared at once: only the middle is worked out', () => {
    const lines = Array.from({ length: 5000 }, (_, i) => `line ${i}`)
    const changed = [...lines.slice(0, 2500), 'a different line', ...lines.slice(2501)]

    const result = diffLines(lines.join('\n'), changed.join('\n'))

    expect(result.tooLong).toBe(false)
    expect(result.lines).toHaveLength(5001)
    expect(result.lines.filter((line) => line.kind !== 'same')).toEqual([
      { kind: 'removed', text: 'line 2500' },
      { kind: 'added', text: 'a different line' },
    ])
  })

  it('what is left to compare may have the most lines allowed', () => {
    const older = Array.from({ length: MAX_COMPARED_LINES }, (_, i) => `old ${i}`).join('\n')
    const newer = Array.from({ length: MAX_COMPARED_LINES }, (_, i) => `new ${i}`).join('\n')

    const result = diffLines(older, newer)

    expect(result.tooLong).toBe(false)
    expect(result.lines).toHaveLength(2 * MAX_COMPARED_LINES)
  })

  it('beyond that it says so and compares nothing, whichever side is too long', () => {
    const many = Array.from({ length: MAX_COMPARED_LINES + 1 }, (_, i) => `line ${i}`).join('\n')

    expect(diffLines(many, 'short')).toEqual({ lines: [], tooLong: true })
    expect(diffLines('short', many)).toEqual({ lines: [], tooLong: true })
  })
})
