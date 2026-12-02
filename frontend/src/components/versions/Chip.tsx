import { cn } from '@/utils/utils'

/** A small rounded label; the colours come from the caller (see utils/ruleCheckText). */
export function Chip({ tone, children }: { tone: string; children: React.ReactNode }) {
    return <span className={cn('inline-block rounded-full px-2 py-0.5 text-xs font-medium', tone)}>{children}</span>
}
