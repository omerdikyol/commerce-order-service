import { useEffect, useState } from 'react';
import { ArrowLeftRight, PlusCircle, RefreshCw } from 'lucide-react';
import { api, FxRate, Wallet } from '../api/client';
import { money, StatusBadge } from '../components/Badge';

const CURRENCIES = ['USD', 'EUR', 'GBP', 'TRY'] as const;

export function WalletsFxView({ token }: { token: string }) {
  const [selectedCurrency, setSelectedCurrency] = useState<string>('USD');
  const [wallets, setWallets] = useState<Record<string, Wallet>>({});
  const [rates, setRates] = useState<FxRate[]>([]);
  const [topUpAmount, setTopUpAmount] = useState('500.00');
  const [topUpDesc, setTopUpDesc] = useState('Treasury top-up');
  const [fxFrom, setFxFrom] = useState('USD');
  const [fxTo, setFxTo] = useState('EUR');
  const [fxAmount, setFxAmount] = useState('100.00');
  const [message, setMessage] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);

  async function refresh() {
    setLoading(true);
    try {
      const [usd, eur, gbp, tr, fx] = await Promise.all([
        api.getWallet(token, 'USD'),
        api.getWallet(token, 'EUR'),
        api.getWallet(token, 'GBP'),
        api.getWallet(token, 'TRY'),
        api.listFxRates(token),
      ]);
      setWallets({ USD: usd, EUR: eur, GBP: gbp, TRY: tr });
      setRates(fx);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to load wallets');
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => {
    refresh();
  }, [token]);

  async function handleTopUp(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    setMessage(null);
    try {
      const key = `ui-topup-${crypto.randomUUID()}`;
      const updated = await api.topUpWallet(token, parseFloat(topUpAmount), topUpDesc, key);
      setMessage(`Credited ${money(parseFloat(topUpAmount), 'USD')} (new balance: ${money(updated.balance, 'USD')})`);
      await refresh();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Top-up failed');
    }
  }

  async function handleFx(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    setMessage(null);
    try {
      const key = `ui-fx-${crypto.randomUUID()}`;
      const res = await api.exchangeFx(token, fxFrom, fxTo, parseFloat(fxAmount), key);
      setMessage(
        `4-leg FX settled: -${money(res.debitedAmount, res.fromCurrency)} -> +${money(res.creditedAmount, res.toCurrency)} @ ${res.appliedRate} (tx #${res.sourceLedgerTxId} & #${res.targetLedgerTxId})`,
      );
      setSelectedCurrency(fxTo);
      await refresh();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'FX exchange failed');
    }
  }

  const activeRate = rates.find((r) => r.baseCurrency === fxFrom && r.quoteCurrency === fxTo);
  const previewQuote = activeRate ? parseFloat(fxAmount || '0') * activeRate.rate : null;
  const activeWallet = wallets[selectedCurrency];

  return (
    <div className="space-y-6">
      <div className="flex items-center justify-between">
        <div>
          <h2 className="text-lg font-semibold text-white">Multi-Currency Wallets & 4-Leg FX</h2>
          <p className="text-xs text-zinc-400">
            Double-entry append-only balances with per-currency zero-sum clearing via FX_POSITION accounts.
          </p>
        </div>
        <button
          onClick={refresh}
          disabled={loading}
          className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-zinc-900 border border-zinc-800 hover:border-zinc-700 text-xs text-zinc-200 cursor-pointer"
        >
          <RefreshCw className={`w-3.5 h-3.5 ${loading ? 'animate-spin' : ''}`} /> Refresh
        </button>
      </div>

      {message && (
        <div className="rounded-lg bg-emerald-500/10 border border-emerald-500/30 px-4 py-2.5 text-xs text-emerald-300 font-mono">
          {message}
        </div>
      )}
      {error && (
        <div className="rounded-lg bg-rose-500/10 border border-rose-500/30 px-4 py-2.5 text-xs text-rose-300">
          {error}
        </div>
      )}

      <div className="grid grid-cols-2 lg:grid-cols-4 gap-4">
        {CURRENCIES.map((ccy) => {
          const w = wallets[ccy];
          const selected = selectedCurrency === ccy;
          return (
            <button
              key={ccy}
              onClick={() => setSelectedCurrency(ccy)}
              className={`text-left rounded-xl p-4 border transition cursor-pointer ${
                selected
                  ? 'bg-zinc-900 border-emerald-500/60 ring-1 ring-emerald-500/20'
                  : 'bg-zinc-900/50 border-zinc-800 hover:border-zinc-700'
              }`}
            >
              <div className="flex items-center justify-between text-xs text-zinc-400">
                <span className="font-mono">{ccy} WALLET</span>
                <span className="text-[10px] text-zinc-500">{w?.accountCode ?? '...'}</span>
              </div>
              <div className="mt-2 text-xl font-semibold font-mono tabular-nums text-white">
                {money(w?.balance, ccy)}
              </div>
            </button>
          );
        })}
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
        <form onSubmit={handleTopUp} className="rounded-xl bg-zinc-900/60 border border-zinc-800 p-5 space-y-4">
          <div className="flex items-center gap-2 text-sm font-medium text-white">
            <PlusCircle className="w-4 h-4 text-emerald-400" /> Fund USD Wallet (Idempotent Top-Up)
          </div>
          <div className="grid grid-cols-2 gap-3">
            <div>
              <label className="block text-xs text-zinc-400 mb-1">Amount (USD)</label>
              <input
                type="number"
                step="0.01"
                min="0.01"
                required
                value={topUpAmount}
                onChange={(e) => setTopUpAmount(e.target.value)}
                className="w-full rounded-lg bg-zinc-950 border border-zinc-800 px-3 py-2 text-sm font-mono text-white"
              />
            </div>
            <div>
              <label className="block text-xs text-zinc-400 mb-1">Description</label>
              <input
                value={topUpDesc}
                onChange={(e) => setTopUpDesc(e.target.value)}
                className="w-full rounded-lg bg-zinc-950 border border-zinc-800 px-3 py-2 text-sm text-white"
              />
            </div>
          </div>
          <button
            type="submit"
            className="px-4 py-2 rounded-lg bg-emerald-500 hover:bg-emerald-400 text-zinc-950 font-semibold text-xs cursor-pointer"
          >
            Post Double-Entry Top-Up
          </button>
        </form>

        <form onSubmit={handleFx} className="rounded-xl bg-zinc-900/60 border border-zinc-800 p-5 space-y-4">
          <div className="flex items-center gap-2 text-sm font-medium text-white">
            <ArrowLeftRight className="w-4 h-4 text-sky-400" /> 4-Leg Multi-Currency FX Exchange
          </div>
          <div className="grid grid-cols-3 gap-3">
            <div>
              <label className="block text-xs text-zinc-400 mb-1">From</label>
              <select
                value={fxFrom}
                onChange={(e) => setFxFrom(e.target.value)}
                className="w-full rounded-lg bg-zinc-950 border border-zinc-800 px-3 py-2 text-sm font-mono text-white"
              >
                {CURRENCIES.map((c) => (
                  <option key={c} value={c}>{c}</option>
                ))}
              </select>
            </div>
            <div>
              <label className="block text-xs text-zinc-400 mb-1">To</label>
              <select
                value={fxTo}
                onChange={(e) => setFxTo(e.target.value)}
                className="w-full rounded-lg bg-zinc-950 border border-zinc-800 px-3 py-2 text-sm font-mono text-white"
              >
                {CURRENCIES.map((c) => (
                  <option key={c} value={c}>{c}</option>
                ))}
              </select>
            </div>
            <div>
              <label className="block text-xs text-zinc-400 mb-1">Amount</label>
              <input
                type="number"
                step="0.01"
                min="0.01"
                required
                value={fxAmount}
                onChange={(e) => setFxAmount(e.target.value)}
                className="w-full rounded-lg bg-zinc-950 border border-zinc-800 px-3 py-2 text-sm font-mono text-white"
              />
            </div>
          </div>
          <div className="flex items-center justify-between text-xs text-zinc-400">
            <span>
              {activeRate && previewQuote !== null
                ? `Rate: 1 ${fxFrom} = ${activeRate.rate} ${fxTo} · Est. ${money(previewQuote, fxTo)}`
                : 'Select a supported pair (USD ↔ EUR / GBP / TRY)'}
            </span>
            <button
              type="submit"
              disabled={!activeRate}
              className="px-4 py-2 rounded-lg bg-sky-500 hover:bg-sky-400 disabled:opacity-40 text-zinc-950 font-semibold text-xs cursor-pointer"
            >
              Execute FX
            </button>
          </div>
        </form>
      </div>

      <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 overflow-hidden">
        <div className="px-5 py-3.5 border-b border-zinc-800 flex items-center justify-between">
          <h3 className="text-sm font-medium text-white">
            Recent Ledger Entries · <span className="font-mono text-emerald-400">{activeWallet?.accountCode}</span>
          </h3>
          <span className="text-xs text-zinc-500">{activeWallet?.recentEntries.length ?? 0} entries</span>
        </div>
        <div className="overflow-x-auto">
          <table className="w-full text-xs">
            <thead className="bg-zinc-950/60 text-zinc-400 text-left">
              <tr>
                <th className="px-4 py-2.5">Tx #</th>
                <th className="px-4 py-2.5">Type</th>
                <th className="px-4 py-2.5">Direction</th>
                <th className="px-4 py-2.5 text-right">Amount</th>
                <th className="px-4 py-2.5">Description</th>
                <th className="px-4 py-2.5">Timestamp</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-zinc-800/70">
              {(activeWallet?.recentEntries ?? []).map((entry) => (
                <tr key={entry.id} className="hover:bg-zinc-800/30">
                  <td className="px-4 py-2.5 font-mono text-zinc-300">#{entry.transactionId}</td>
                  <td className="px-4 py-2.5 font-mono text-zinc-400">{entry.referenceType}</td>
                  <td className="px-4 py-2.5"><StatusBadge value={entry.direction} /></td>
                  <td className="px-4 py-2.5 text-right font-mono tabular-nums text-white">
                    {money(entry.amount, selectedCurrency)}
                  </td>
                  <td className="px-4 py-2.5 text-zinc-300">{entry.description}</td>
                  <td className="px-4 py-2.5 font-mono text-zinc-500">{entry.createdAt?.replace('T', ' ').slice(0, 19)}</td>
                </tr>
              ))}
              {(activeWallet?.recentEntries ?? []).length === 0 && (
                <tr>
                  <td colSpan={6} className="px-4 py-8 text-center text-zinc-500">
                    No ledger entries for {selectedCurrency} yet.
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}
