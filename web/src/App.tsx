import { useEffect, useState } from 'react';
import {
  Activity,
  Bell,
  LayoutDashboard,
  LogOut,
  Scale,
  ShieldCheck,
  ShoppingCart,
  Wallet as WalletIcon,
} from 'lucide-react';
import { api, AuthSession, loadSession, ReconciliationReport, saveSession, Wallet } from './api/client';
import { money, StatusBadge } from './components/Badge';
import { AuthView } from './views/AuthView';
import { LedgerView } from './views/LedgerView';
import { OpsAuditView } from './views/OpsAuditView';
import { OrdersSagaView } from './views/OrdersSagaView';
import { WalletsFxView } from './views/WalletsFxView';
import { WebhooksView } from './views/WebhooksView';

type Tab = 'overview' | 'wallets' | 'orders' | 'ledger' | 'webhooks' | 'ops';

export default function App() {
  const [session, setSession] = useState<AuthSession | null>(() => loadSession());
  const [tab, setTab] = useState<Tab>('overview');
  const [usdWallet, setUsdWallet] = useState<Wallet | null>(null);
  const [reconcile, setReconcile] = useState<ReconciliationReport | null>(null);
  const [outbox, setOutbox] = useState<{ pending: number; published: number; deadLetter: number } | null>(null);
  const [orderCount, setOrderCount] = useState<number>(0);

  function handleAuth(next: AuthSession) {
    saveSession(next);
    setSession(next);
  }

  function handleLogout() {
    saveSession(null);
    setSession(null);
  }

  useEffect(() => {
    if (!session || tab !== 'overview') return;
    const t = session.accessToken;
    api.getWallet(t, 'USD').then(setUsdWallet).catch(() => {});
    api.listOrdersPaged(t, undefined, 0, 1).then((p) => setOrderCount(p.totalElements)).catch(() => {});
    if (session.role === 'ADMIN') {
      api.reconcile(t).then(setReconcile).catch(() => {});
      api.outboxStats(t).then(setOutbox).catch(() => {});
    }
  }, [session, tab]);

  if (!session) {
    return <AuthView onAuthenticated={handleAuth} />;
  }

  const navItems: Array<{ id: Tab; label: string; icon: typeof LayoutDashboard }> = [
    { id: 'overview', label: 'Overview', icon: LayoutDashboard },
    { id: 'wallets', label: 'Wallets & FX', icon: WalletIcon },
    { id: 'orders', label: 'Orders & Saga', icon: ShoppingCart },
    { id: 'ledger', label: 'Trial Balance', icon: Scale },
    { id: 'webhooks', label: 'Webhooks', icon: Bell },
    { id: 'ops', label: 'Outbox & Audit', icon: Activity },
  ];

  return (
    <div className="min-h-screen flex bg-zinc-950 text-zinc-100">
      <aside className="w-60 shrink-0 border-r border-zinc-800/80 bg-zinc-950 flex flex-col justify-between p-4">
        <div className="space-y-6">
          <div className="flex items-center gap-2.5 px-2">
            <div className="w-8 h-8 rounded-lg bg-emerald-500/15 border border-emerald-500/30 flex items-center justify-center">
              <ShieldCheck className="w-4 h-4 text-emerald-400" />
            </div>
            <div>
              <div className="text-sm font-semibold text-white leading-tight">Commerce</div>
              <div className="text-[11px] text-zinc-500">Payments Control Plane</div>
            </div>
          </div>

          <nav className="space-y-1">
            {navItems.map((item) => {
              const Icon = item.icon;
              const active = tab === item.id;
              return (
                <button
                  key={item.id}
                  onClick={() => setTab(item.id)}
                  className={`w-full flex items-center gap-2.5 px-3 py-2 rounded-lg text-xs font-medium transition cursor-pointer ${
                    active
                      ? 'bg-zinc-900 text-white border border-zinc-800'
                      : 'text-zinc-400 hover:text-zinc-200 hover:bg-zinc-900/50'
                  }`}
                >
                  <Icon className={`w-4 h-4 ${active ? 'text-emerald-400' : 'text-zinc-500'}`} />
                  {item.label}
                </button>
              );
            })}
          </nav>
        </div>

        <div className="border-t border-zinc-800/80 pt-4 space-y-3">
          <div className="px-2">
            <div className="text-xs font-medium text-white truncate">{session.username}</div>
            <div className="text-[11px] font-mono text-zinc-500">{session.role} · id #{session.userId}</div>
          </div>
          <button
            onClick={handleLogout}
            className="w-full flex items-center gap-2 px-3 py-2 rounded-lg text-xs text-zinc-400 hover:text-rose-300 hover:bg-rose-500/10 transition cursor-pointer"
          >
            <LogOut className="w-3.5 h-3.5" /> Sign Out
          </button>
        </div>
      </aside>

      <main className="flex-1 p-6 lg:p-8 overflow-y-auto max-w-6xl">
        {tab === 'overview' && (
          <div className="space-y-6">
            <div>
              <h1 className="text-xl font-semibold text-white">System Overview</h1>
              <p className="text-xs text-zinc-400 mt-0.5">
                Live double-entry ledger, Kafka transactional outbox, and payment saga telemetry.
              </p>
            </div>

            <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4">
              <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 p-4">
                <div className="text-xs text-zinc-400">USD Wallet Balance</div>
                <div className="mt-2 text-xl font-mono font-semibold text-white">
                  {money(usdWallet?.balance, 'USD')}
                </div>
              </div>
              <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 p-4">
                <div className="text-xs text-zinc-400">Total Orders</div>
                <div className="mt-2 text-xl font-mono font-semibold text-white">{orderCount}</div>
              </div>
              <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 p-4">
                <div className="text-xs text-zinc-400">Ledger Reconciliation</div>
                <div className="mt-2">
                  {reconcile ? (
                    <StatusBadge value={reconcile.balanced ? 'BALANCED' : 'FAILED'} />
                  ) : (
                    <span className="text-xs text-zinc-500">Admin only</span>
                  )}
                </div>
              </div>
              <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 p-4">
                <div className="text-xs text-zinc-400">Outbox Published / Pending</div>
                <div className="mt-2 text-xl font-mono font-semibold text-emerald-300">
                  {outbox ? `${outbox.published} / ${outbox.pending}` : '—'}
                </div>
              </div>
            </div>

            <div className="grid grid-cols-1 md:grid-cols-3 gap-4">
              <button
                onClick={() => setTab('wallets')}
                className="text-left rounded-xl bg-zinc-900/60 border border-zinc-800 hover:border-emerald-500/40 p-5 space-y-1.5 transition cursor-pointer"
              >
                <div className="text-sm font-medium text-white">Top Up & 4-Leg FX →</div>
                <div className="text-xs text-zinc-400">
                  Convert USD to EUR, GBP, or TRY via zero-sum FX_POSITION clearing accounts.
                </div>
              </button>
              <button
                onClick={() => setTab('orders')}
                className="text-left rounded-xl bg-zinc-900/60 border border-zinc-800 hover:border-emerald-500/40 p-5 space-y-1.5 transition cursor-pointer"
              >
                <div className="text-sm font-medium text-white">Trigger Order Saga & Refunds →</div>
                <div className="text-xs text-zinc-400">
                  Place orders, test SHA-256 idempotency conflicts, trigger low-stock compensation, or issue partial refunds.
                </div>
              </button>
              <button
                onClick={() => setTab('ledger')}
                className="text-left rounded-xl bg-zinc-900/60 border border-zinc-800 hover:border-emerald-500/40 p-5 space-y-1.5 transition cursor-pointer"
              >
                <div className="text-sm font-medium text-white">Verify Trial Balance →</div>
                <div className="text-xs text-zinc-400">
                  Run on-demand double-entry reconciliation across all user, escrow, revenue, and FX accounts.
                </div>
              </button>
            </div>
          </div>
        )}
        {tab === 'wallets' && <WalletsFxView token={session.accessToken} />}
        {tab === 'orders' && <OrdersSagaView token={session.accessToken} />}
        {tab === 'ledger' && <LedgerView token={session.accessToken} />}
        {tab === 'webhooks' && <WebhooksView token={session.accessToken} />}
        {tab === 'ops' && <OpsAuditView token={session.accessToken} />}
      </main>
    </div>
  );
}
