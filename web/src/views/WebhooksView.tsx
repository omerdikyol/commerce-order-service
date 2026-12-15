import { useEffect, useState } from 'react';
import { Bell, Copy, RefreshCw, Trash2 } from 'lucide-react';
import { api, WebhookDelivery, WebhookEndpoint } from '../api/client';
import { StatusBadge } from '../components/Badge';

const EVENT_OPTIONS = ['StockReservedEvent', 'PaymentFailedEvent', 'PaymentRefundedEvent'];

export function WebhooksView({ token }: { token: string }) {
  const [endpoints, setEndpoints] = useState<WebhookEndpoint[]>([]);
  const [url, setUrl] = useState('https://webhook.site/your-endpoint');
  const [selectedEvents, setSelectedEvents] = useState<string[]>(['StockReservedEvent', 'PaymentRefundedEvent']);
  const [createdSecret, setCreatedSecret] = useState<string | null>(null);
  const [deliveries, setDeliveries] = useState<WebhookDelivery[]>([]);
  const [activeEndpointId, setActiveEndpointId] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);

  async function refresh() {
    try {
      const list = await api.listWebhooks(token);
      setEndpoints(list);
      if (activeEndpointId) {
        const dels = await api.listWebhookDeliveries(token, activeEndpointId);
        setDeliveries(dels);
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to load webhooks');
    }
  }

  useEffect(() => {
    refresh();
  }, [token]);

  async function handleCreate(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    setCreatedSecret(null);
    try {
      const created = await api.createWebhook(token, url, selectedEvents);
      setCreatedSecret(created.signingSecret);
      await refresh();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to create webhook');
    }
  }

  async function handleInspect(id: number) {
    setActiveEndpointId(id);
    try {
      const dels = await api.listWebhookDeliveries(token, id);
      setDeliveries(dels);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to load deliveries');
    }
  }

  async function handleDelete(id: number) {
    try {
      await api.deleteWebhook(token, id);
      if (activeEndpointId === id) {
        setActiveEndpointId(null);
        setDeliveries([]);
      }
      await refresh();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Delete failed');
    }
  }

  function toggleEvent(evt: string) {
    setSelectedEvents((prev) => (prev.includes(evt) ? prev.filter((e) => e !== evt) : [...prev, evt]));
  }

  return (
    <div className="space-y-6">
      <div className="flex items-center justify-between">
        <div>
          <h2 className="text-lg font-semibold text-white">Signed Outbound Webhooks (HMAC-SHA256)</h2>
          <p className="text-xs text-zinc-400">
            Every delivery carries <code className="text-emerald-300">X-Commerce-Signature: t=&lt;epoch&gt;,v1=&lt;hmac&gt;</code> with exponential backoff retries.
          </p>
        </div>
        <button
          onClick={refresh}
          className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg bg-zinc-900 border border-zinc-800 hover:border-zinc-700 text-xs text-zinc-200 cursor-pointer"
        >
          <RefreshCw className="w-3.5 h-3.5" /> Refresh
        </button>
      </div>

      {createdSecret && (
        <div className="rounded-lg bg-emerald-500/10 border border-emerald-500/30 p-4 flex items-center justify-between gap-4">
          <div className="text-xs text-emerald-200">
            <div className="font-semibold">Signing secret generated (shown once):</div>
            <div className="font-mono mt-1 break-all text-emerald-300">{createdSecret}</div>
          </div>
          <button
            onClick={() => navigator.clipboard.writeText(createdSecret)}
            className="inline-flex items-center gap-1 px-3 py-1.5 rounded-lg bg-emerald-500 text-zinc-950 font-semibold text-xs shrink-0 cursor-pointer"
          >
            <Copy className="w-3.5 h-3.5" /> Copy
          </button>
        </div>
      )}

      {error && (
        <div className="rounded-lg bg-rose-500/10 border border-rose-500/30 px-4 py-2.5 text-xs text-rose-300">
          {error}
        </div>
      )}

      <form onSubmit={handleCreate} className="rounded-xl bg-zinc-900/60 border border-zinc-800 p-5 space-y-4">
        <div className="flex items-center gap-2 text-sm font-medium text-white">
          <Bell className="w-4 h-4 text-emerald-400" /> Register Webhook Endpoint
        </div>
        <div>
          <label className="block text-xs text-zinc-400 mb-1">Endpoint URL</label>
          <input
            required
            type="url"
            value={url}
            onChange={(e) => setUrl(e.target.value)}
            className="w-full rounded-lg bg-zinc-950 border border-zinc-800 px-3 py-2 text-sm font-mono text-white"
          />
        </div>
        <div className="flex flex-wrap gap-2">
          {EVENT_OPTIONS.map((evt) => {
            const active = selectedEvents.includes(evt);
            return (
              <button
                type="button"
                key={evt}
                onClick={() => toggleEvent(evt)}
                className={`px-3 py-1 rounded-md text-xs font-mono border cursor-pointer ${
                  active
                    ? 'bg-emerald-500/15 border-emerald-500/40 text-emerald-300'
                    : 'bg-zinc-950 border-zinc-800 text-zinc-400'
                }`}
              >
                {evt}
              </button>
            );
          })}
        </div>
        <button
          type="submit"
          className="px-4 py-2 rounded-lg bg-emerald-500 hover:bg-emerald-400 text-zinc-950 font-semibold text-xs cursor-pointer"
        >
          Register Endpoint
        </button>
      </form>

      <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 overflow-hidden">
        <div className="px-5 py-3.5 border-b border-zinc-800 text-sm font-medium text-white">
          Endpoints ({endpoints.length})
        </div>
        <div className="divide-y divide-zinc-800/70">
          {endpoints.map((ep) => (
            <div key={ep.id} className="px-5 py-3.5 flex items-center justify-between gap-4 text-xs">
              <div className="space-y-1 min-w-0">
                <div className="font-mono text-white truncate">{ep.url}</div>
                <div className="text-zinc-400 font-mono">
                  Events: {ep.subscribedEvents} · Secret: {ep.signingSecret} · Failures: {ep.consecutiveFailures}
                </div>
              </div>
              <div className="flex items-center gap-3 shrink-0">
                <StatusBadge value={ep.active ? 'BALANCED' : 'FAILED'} />
                <button
                  onClick={() => handleInspect(ep.id)}
                  className="text-emerald-400 hover:underline font-medium cursor-pointer"
                >
                  Deliveries
                </button>
                <button
                  onClick={() => handleDelete(ep.id)}
                  className="text-rose-400 hover:text-rose-300 cursor-pointer"
                >
                  <Trash2 className="w-4 h-4" />
                </button>
              </div>
            </div>
          ))}
          {endpoints.length === 0 && (
            <div className="px-5 py-8 text-center text-xs text-zinc-500">No webhook endpoints registered yet.</div>
          )}
        </div>
      </div>

      {activeEndpointId && (
        <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 overflow-hidden">
          <div className="px-5 py-3.5 border-b border-zinc-800 text-sm font-medium text-white">
            Delivery Audit Log · Endpoint #{activeEndpointId}
          </div>
          <div className="overflow-x-auto">
            <table className="w-full text-xs">
              <thead className="bg-zinc-950/60 text-zinc-400 text-left">
                <tr>
                  <th className="px-4 py-2.5">Event Type</th>
                  <th className="px-4 py-2.5">Status</th>
                  <th className="px-4 py-2.5">Attempts</th>
                  <th className="px-4 py-2.5">HTTP</th>
                  <th className="px-4 py-2.5">Error</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-zinc-800/70">
                {deliveries.map((d) => (
                  <tr key={d.id}>
                    <td className="px-4 py-2.5 font-mono text-white">{d.eventType}</td>
                    <td className="px-4 py-2.5"><StatusBadge value={d.status} /></td>
                    <td className="px-4 py-2.5 font-mono text-zinc-300">{d.attemptCount}</td>
                    <td className="px-4 py-2.5 font-mono text-zinc-300">{d.lastHttpStatus ?? '—'}</td>
                    <td className="px-4 py-2.5 font-mono text-rose-300">{d.lastError ?? '—'}</td>
                  </tr>
                ))}
                {deliveries.length === 0 && (
                  <tr>
                    <td colSpan={5} className="px-4 py-6 text-center text-zinc-500">No deliveries yet.</td>
                  </tr>
                )}
              </tbody>
            </table>
          </div>
        </div>
      )}
    </div>
  );
}
