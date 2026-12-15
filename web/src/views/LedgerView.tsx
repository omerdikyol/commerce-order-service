import { useEffect, useState } from 'react';
import { CheckCircle2, RefreshCw, Scale } from 'lucide-react';
import { api, ReconciliationReport, TrialBalance } from '../api/client';
import { money, StatusBadge } from '../components/Badge';

export function LedgerView({ token }: { token: string }) {
  const [report, setReport] = useState<ReconciliationReport | null>(null);
  const [trial, setTrial] = useState<TrialBalance | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);

  async function refresh() {
    setLoading(true);
    setError(null);
    try {
      const [rec, tb] = await Promise.all([api.reconcile(token), api.trialBalance(token)]);
      setReport(rec);
      setTrial(tb);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Admin role required to inspect ledger reconciliation');
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => {
    refresh();
  }, [token]);

  return (
    <div className="space-y-6">
      <div className="flex items-center justify-between">
        <div>
          <h2 className="text-lg font-semibold text-white">Ledger Reconciliation & Trial Balance</h2>
          <p className="text-xs text-zinc-400">
            Verifies zero unbalanced transactions, zero materialized drift, zero negative restricted accounts, and per-currency zero-sum.
          </p>
        </div>
        <button
          onClick={refresh}
          disabled={loading}
          className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-emerald-500 hover:bg-emerald-400 text-zinc-950 font-semibold text-xs cursor-pointer"
        >
          <RefreshCw className={`w-3.5 h-3.5 ${loading ? 'animate-spin' : ''}`} /> Run Reconciliation
        </button>
      </div>

      {error && (
        <div className="rounded-lg bg-rose-500/10 border border-rose-500/30 px-4 py-2.5 text-xs text-rose-300">
          {error}
        </div>
      )}

      {report && (
        <div className="grid grid-cols-2 lg:grid-cols-4 gap-4">
          <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 p-4">
            <div className="text-xs text-zinc-400">Status</div>
            <div className="mt-2 flex items-center gap-2">
              <CheckCircle2 className={`w-5 h-5 ${report.balanced ? 'text-emerald-400' : 'text-rose-400'}`} />
              <StatusBadge value={report.balanced ? 'BALANCED' : 'FAILED'} />
            </div>
          </div>
          <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 p-4">
            <div className="text-xs text-zinc-400">Unbalanced Transactions</div>
            <div className="mt-2 text-xl font-mono text-white">{report.unbalancedTransactions}</div>
          </div>
          <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 p-4">
            <div className="text-xs text-zinc-400">Drifted Accounts</div>
            <div className="mt-2 text-xl font-mono text-white">{report.driftedAccounts}</div>
          </div>
          <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 p-4">
            <div className="text-xs text-zinc-400">Global Net Balance</div>
            <div className="mt-2 text-xl font-mono text-emerald-400">{money(report.globalNetBalance, '')}</div>
          </div>
        </div>
      )}

      {trial && (
        <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 overflow-hidden">
          <div className="px-5 py-3.5 border-b border-zinc-800 flex items-center justify-between">
            <div className="flex items-center gap-2 text-sm font-medium text-white">
              <Scale className="w-4 h-4 text-emerald-400" /> Full Trial Balance ({trial.accounts.length} accounts)
            </div>
            <div className="text-xs font-mono text-zinc-400">
              Credits: <span className="text-emerald-300">{trial.totalCredits.toFixed(2)}</span> · Debits:{' '}
              <span className="text-rose-300">{trial.totalDebits.toFixed(2)}</span> · Net:{' '}
              <span className="text-white">{trial.netBalance.toFixed(2)}</span>
            </div>
          </div>
          <div className="overflow-x-auto">
            <table className="w-full text-xs">
              <thead className="bg-zinc-950/60 text-zinc-400 text-left">
                <tr>
                  <th className="px-4 py-2.5">Account Code</th>
                  <th className="px-4 py-2.5">Type</th>
                  <th className="px-4 py-2.5">Currency</th>
                  <th className="px-4 py-2.5 text-right">Balance</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-zinc-800/70">
                {trial.accounts.map((a) => (
                  <tr key={a.accountId} className="hover:bg-zinc-800/30">
                    <td className="px-4 py-2.5 font-mono text-white">{a.code}</td>
                    <td className="px-4 py-2.5 font-mono text-zinc-400">{a.accountType}</td>
                    <td className="px-4 py-2.5 font-mono text-zinc-300">{a.currency}</td>
                    <td
                      className={`px-4 py-2.5 text-right font-mono tabular-nums ${
                        a.balance < 0 ? 'text-rose-300' : 'text-emerald-300'
                      }`}
                    >
                      {money(a.balance, a.currency)}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}
    </div>
  );
}
