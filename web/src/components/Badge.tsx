export function StatusBadge({ value }: { value: string }) {
  const styles: Record<string, string> = {
    CONFIRMED: 'bg-emerald-500/15 text-emerald-300 border-emerald-500/30',
    CAPTURED: 'bg-emerald-500/15 text-emerald-300 border-emerald-500/30',
    DELIVERED: 'bg-emerald-500/15 text-emerald-300 border-emerald-500/30',
    PUBLISHED: 'bg-emerald-500/15 text-emerald-300 border-emerald-500/30',
    BALANCED: 'bg-emerald-500/15 text-emerald-300 border-emerald-500/30',
    CREDIT: 'bg-emerald-500/15 text-emerald-300 border-emerald-500/30',
    PAID: 'bg-sky-500/15 text-sky-300 border-sky-500/30',
    AUTHORIZED: 'bg-sky-500/15 text-sky-300 border-sky-500/30',
    PENDING: 'bg-amber-500/15 text-amber-300 border-amber-500/30',
    COMPENSATING: 'bg-amber-500/15 text-amber-300 border-amber-500/30',
    PARTIALLY_REFUNDED: 'bg-amber-500/15 text-amber-300 border-amber-500/30',
    REFUNDED: 'bg-violet-500/15 text-violet-300 border-violet-500/30',
    VOIDED: 'bg-zinc-500/20 text-zinc-300 border-zinc-500/30',
    CANCELLED: 'bg-rose-500/15 text-rose-300 border-rose-500/30',
    FAILED: 'bg-rose-500/15 text-rose-300 border-rose-500/30',
    DEAD_LETTER: 'bg-rose-500/15 text-rose-300 border-rose-500/30',
    DEBIT: 'bg-rose-500/15 text-rose-300 border-rose-500/30',
  };
  const cls = styles[value] ?? 'bg-zinc-800 text-zinc-300 border-zinc-700';
  return (
    <span className={`inline-flex items-center px-2 py-0.5 text-xs font-medium rounded-md border font-mono ${cls}`}>
      {value}
    </span>
  );
}

export function money(amount: number | undefined | null, currency = 'USD') {
  const num = Number(amount ?? 0);
  return `${num.toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 })} ${currency}`;
}
