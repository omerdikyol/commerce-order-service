import { useEffect, useState } from 'react';
import { RefreshCw, RotateCw, ShieldAlert } from 'lucide-react';
import { api, AuditLog, OutboxEvent } from '../api/client';
import { StatusBadge } from '../components/Badge';

export function OpsAuditView({ token }: { token: string }) {
  const [stats, setStats] = useState<{ pending: number; published: number; deadLetter: number } | null>(null);
  const [deadLetters, setDeadLetters] = useState<OutboxEvent[]>([]);
  const [auditLogs, setAuditLogs] = useState<AuditLog[]>([]);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  async function refresh() {
    setError(null);
    try {
      const [s, dl, logs] = await Promise.all([
        api.outboxStats(token),
        api.outboxDeadLetter(token),
        api.listAuditLogs(token),
      ]);
      setStats(s);
      setDeadLetters(dl);
      setAuditLogs(logs.content);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Admin role required for outbox & audit logs');
    }
  }

  useEffect(() => {
    refresh();
  }, [token]);

  async function handleReplay(eventId: string) {
    setNotice(null);
    setError(null);
    try {
      await api.replayOutbox(token, eventId);
      setNotice(`Outbox event ${eventId} reset to PENDING for immediate Kafka relay.`);
      await refresh();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Replay failed');
    }
  }

  return (
    <div className="space-y-6">
      <div className="flex items-center justify-between">
        <div>
          <h2 className="text-lg font-semibold text-white">Outbox Relay, DLQ & Immutable Audit Trail</h2>
          <p className="text-xs text-zinc-400">
            Inspect transactional outbox health, replay dead-lettered events, and trace financial actions by OpenTelemetry traceId.
          </p>
        </div>
        <button
          onClick={refresh}
          className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-zinc-900 border border-zinc-800 hover:border-zinc-700 text-xs text-zinc-200 cursor-pointer"
        >
          <RefreshCw className="w-3.5 h-3.5" /> Refresh
        </button>
      </div>

      {notice && (
        <div className="rounded-lg bg-emerald-500/10 border border-emerald-500/30 px-4 py-2.5 text-xs text-emerald-300">
          {notice}
        </div>
      )}
      {error && (
        <div className="rounded-lg bg-rose-500/10 border border-rose-500/30 px-4 py-2.5 text-xs text-rose-300">
          {error}
        </div>
      )}

      {stats && (
        <div className="grid grid-cols-3 gap-4">
          <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 p-4">
            <div className="text-xs text-zinc-400">Outbox Pending</div>
            <div className="mt-2 text-2xl font-mono text-amber-300">{stats.pending}</div>
          </div>
          <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 p-4">
            <div className="text-xs text-zinc-400">Outbox Published</div>
            <div className="mt-2 text-2xl font-mono text-emerald-300">{stats.published}</div>
          </div>
          <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 p-4">
            <div className="text-xs text-zinc-400">Dead-Letter Queue</div>
            <div className="mt-2 text-2xl font-mono text-rose-300">{stats.deadLetter}</div>
          </div>
        </div>
      )}

      <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 overflow-hidden">
        <div className="px-5 py-3.5 border-b border-zinc-800 flex items-center gap-2 text-sm font-medium text-white">
          <ShieldAlert className="w-4 h-4 text-rose-400" /> Dead-Letter Outbox Events ({deadLetters.length})
        </div>
        <div className="divide-y divide-zinc-800/70">
          {deadLetters.map((ev) => (
            <div key={ev.id} className="px-5 py-3 flex items-center justify-between gap-4 text-xs">
              <div className="space-y-0.5">
                <div className="font-mono text-white">
                  {ev.eventType} · {ev.aggregateType}#{ev.aggregateId} → {ev.topic}
                </div>
                <div className="font-mono text-rose-300">{ev.lastError ?? 'Exhausted retries'}</div>
              </div>
              <button
                onClick={() => handleReplay(ev.id)}
                className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-amber-500 hover:bg-amber-400 text-zinc-950 font-semibold cursor-pointer"
              >
                <RotateCw className="w-3.5 h-3.5" /> Replay
              </button>
            </div>
          ))}
          {deadLetters.length === 0 && (
            <div className="px-5 py-6 text-center text-xs text-zinc-500">Dead-letter queue is empty.</div>
          )}
        </div>
      </div>

      <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 overflow-hidden">
        <div className="px-5 py-3.5 border-b border-zinc-800 text-sm font-medium text-white">
          Immutable Audit Log ({auditLogs.length})
        </div>
        <div className="overflow-x-auto">
          <table className="w-full text-xs">
            <thead className="bg-zinc-950/60 text-zinc-400 text-left">
              <tr>
                <th className="px-4 py-2.5">Action</th>
                <th className="px-4 py-2.5">Resource</th>
                <th className="px-4 py-2.5">OTel Trace ID</th>
                <th className="px-4 py-2.5">Metadata</th>
                <th className="px-4 py-2.5">Timestamp</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-zinc-800/70">
              {auditLogs.map((log) => (
                <tr key={log.id} className="hover:bg-zinc-800/30">
                  <td className="px-4 py-2.5"><StatusBadge value={log.action} /></td>
                  <td className="px-4 py-2.5 font-mono text-zinc-300">{log.resourceType}:{log.resourceId}</td>
                  <td className="px-4 py-2.5 font-mono text-sky-300">{log.traceId ?? '—'}</td>
                  <td className="px-4 py-2.5 font-mono text-zinc-400 max-w-xs truncate">{log.metadata ?? '—'}</td>
                  <td className="px-4 py-2.5 font-mono text-zinc-500">{log.createdAt?.replace('T', ' ').slice(0, 19)}</td>
                </tr>
              ))}
              {auditLogs.length === 0 && (
                <tr>
                  <td colSpan={5} className="px-4 py-6 text-center text-zinc-500">
                    No audit log entries yet. Execute an FX conversion to generate an immutable audit row.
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
