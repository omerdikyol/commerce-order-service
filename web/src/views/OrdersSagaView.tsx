import { useEffect, useState } from 'react';
import { RefreshCw, RotateCcw, ShoppingCart } from 'lucide-react';
import { api, Order, Payment, Product } from '../api/client';
import { money, StatusBadge } from '../components/Badge';

export function OrdersSagaView({ token }: { token: string }) {
  const [products, setProducts] = useState<Product[]>([]);
  const [orders, setOrders] = useState<Order[]>([]);
  const [statusFilter, setStatusFilter] = useState<string>('');
  const [selectedProductId, setSelectedProductId] = useState<number>(0);
  const [quantity, setQuantity] = useState<number>(1);
  const [idempotencyKey, setIdempotencyKey] = useState<string>(() => `ord-${crypto.randomUUID().slice(0, 8)}`);
  const [selectedPayment, setSelectedPayment] = useState<Payment | null>(null);
  const [refundAmount, setRefundAmount] = useState('25.00');
  const [refundReason, setRefundReason] = useState('Customer requested partial refund');
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  async function refresh() {
    try {
      const [prods, page] = await Promise.all([
        api.listProducts(token),
        api.listOrdersPaged(token, statusFilter || undefined, 0, 25),
      ]);
      setProducts(prods);
      if (prods.length > 0 && selectedProductId === 0) {
        setSelectedProductId(prods[0].id);
      }
      setOrders(page.content);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to load orders');
    }
  }

  useEffect(() => {
    refresh();
  }, [token, statusFilter]);

  async function handleCreateOrder(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    setNotice(null);
    try {
      const created = await api.createOrder(token, [{ productId: selectedProductId, quantity }], idempotencyKey);
      setNotice(
        `Order #${created.id} accepted (${created.status}) · Kafka saga running (refreshing in 1s). Reuse the same Idempotency-Key with a different quantity to test 409 SHA-256 payload conflict!`,
      );
      setTimeout(() => refresh(), 1000);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Order creation failed');
    }
  }

  async function inspectPayment(orderId: number) {
    setError(null);
    try {
      const p = await api.getPayment(token, orderId);
      setSelectedPayment(p);
      const remaining = Math.max(0, p.capturedAmount - p.refundedAmount);
      setRefundAmount(remaining.toFixed(2));
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Payment not found yet for this order');
    }
  }

  async function handleRefund(e: React.FormEvent) {
    e.preventDefault();
    if (!selectedPayment) return;
    setError(null);
    setNotice(null);
    try {
      const updated = await api.refundOrder(
        token,
        selectedPayment.orderId,
        parseFloat(refundAmount),
        refundReason,
        `ref-${crypto.randomUUID().slice(0, 8)}`,
      );
      setSelectedPayment(updated);
      setNotice(`Refunded ${money(parseFloat(refundAmount), updated.currency)} on order #${updated.orderId} (status: ${updated.status})`);
      await refresh();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Refund failed');
    }
  }

  return (
    <div className="space-y-6">
      <div className="flex items-center justify-between">
        <div>
          <h2 className="text-lg font-semibold text-white">Orders, Kafka Saga & Refunds</h2>
          <p className="text-xs text-zinc-400">
            Order → Payment (Escrow) → Stock Reservation (Revenue) with automatic compensating refunds on insufficient stock.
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

      <form onSubmit={handleCreateOrder} className="rounded-xl bg-zinc-900/60 border border-zinc-800 p-5 space-y-4">
        <div className="flex items-center gap-2 text-sm font-medium text-white">
          <ShoppingCart className="w-4 h-4 text-emerald-400" /> Place Order (Triggers Async Saga)
        </div>
        <div className="grid grid-cols-1 md:grid-cols-4 gap-3">
          <div className="md:col-span-2">
            <label className="block text-xs text-zinc-400 mb-1">Product (Stock)</label>
            <select
              value={selectedProductId}
              onChange={(e) => setSelectedProductId(Number(e.target.value))}
              className="w-full rounded-lg bg-zinc-950 border border-zinc-800 px-3 py-2 text-sm text-white"
            >
              {products.map((p) => (
                <option key={p.id} value={p.id}>
                  {p.name} — ${p.price.toFixed(2)} (stock: {p.stockQuantity})
                </option>
              ))}
            </select>
          </div>
          <div>
            <label className="block text-xs text-zinc-400 mb-1">Quantity</label>
            <input
              type="number"
              min={1}
              value={quantity}
              onChange={(e) => setQuantity(Number(e.target.value))}
              className="w-full rounded-lg bg-zinc-950 border border-zinc-800 px-3 py-2 text-sm font-mono text-white"
            />
          </div>
          <div>
            <label className="block text-xs text-zinc-400 mb-1">Idempotency-Key</label>
            <div className="flex gap-1.5">
              <input
                value={idempotencyKey}
                onChange={(e) => setIdempotencyKey(e.target.value)}
                className="w-full rounded-lg bg-zinc-950 border border-zinc-800 px-2.5 py-2 text-xs font-mono text-white"
              />
              <button
                type="button"
                title="Generate new key"
                onClick={() => setIdempotencyKey(`ord-${crypto.randomUUID().slice(0, 8)}`)}
                className="px-2.5 rounded-lg bg-zinc-800 hover:bg-zinc-700 text-xs text-zinc-200 cursor-pointer"
              >
                New
              </button>
            </div>
          </div>
        </div>
        <button
          type="submit"
          className="px-4 py-2 rounded-lg bg-emerald-500 hover:bg-emerald-400 text-zinc-950 font-semibold text-xs cursor-pointer"
        >
          Submit Order
        </button>
      </form>

      {selectedPayment && (
        <div className="rounded-xl bg-zinc-900 border border-zinc-700 p-5 space-y-4">
          <div className="flex items-center justify-between">
            <div className="flex items-center gap-3">
              <h3 className="text-sm font-semibold text-white">Payment for Order #{selectedPayment.orderId}</h3>
              <StatusBadge value={selectedPayment.status} />
            </div>
            <button onClick={() => setSelectedPayment(null)} className="text-xs text-zinc-400 hover:text-white cursor-pointer">
              Close
            </button>
          </div>
          <div className="grid grid-cols-3 gap-4 text-xs">
            <div className="rounded-lg bg-zinc-950 p-3 border border-zinc-800">
              <div className="text-zinc-500">Authorized</div>
              <div className="font-mono text-white mt-1">{money(selectedPayment.authorizedAmount, selectedPayment.currency)}</div>
            </div>
            <div className="rounded-lg bg-zinc-950 p-3 border border-zinc-800">
              <div className="text-zinc-500">Captured</div>
              <div className="font-mono text-emerald-300 mt-1">{money(selectedPayment.capturedAmount, selectedPayment.currency)}</div>
            </div>
            <div className="rounded-lg bg-zinc-950 p-3 border border-zinc-800">
              <div className="text-zinc-500">Refunded</div>
              <div className="font-mono text-violet-300 mt-1">{money(selectedPayment.refundedAmount, selectedPayment.currency)}</div>
            </div>
          </div>
          {(selectedPayment.status === 'CAPTURED' || selectedPayment.status === 'PARTIALLY_REFUNDED') && (
            <form onSubmit={handleRefund} className="flex flex-wrap items-end gap-3 pt-2 border-t border-zinc-800">
              <div>
                <label className="block text-xs text-zinc-400 mb-1">Refund Amount</label>
                <input
                  type="number"
                  step="0.01"
                  min="0.01"
                  required
                  value={refundAmount}
                  onChange={(e) => setRefundAmount(e.target.value)}
                  className="w-36 rounded-lg bg-zinc-950 border border-zinc-800 px-3 py-1.5 text-sm font-mono text-white"
                />
              </div>
              <div className="flex-1 min-w-48">
                <label className="block text-xs text-zinc-400 mb-1">Reason</label>
                <input
                  value={refundReason}
                  onChange={(e) => setRefundReason(e.target.value)}
                  className="w-full rounded-lg bg-zinc-950 border border-zinc-800 px-3 py-1.5 text-sm text-white"
                />
              </div>
              <button
                type="submit"
                className="inline-flex items-center gap-1.5 px-4 py-2 rounded-lg bg-violet-500 hover:bg-violet-400 text-zinc-950 font-semibold text-xs cursor-pointer"
              >
                <RotateCcw className="w-3.5 h-3.5" /> Issue Idempotent Refund
              </button>
            </form>
          )}
        </div>
      )}

      <div className="rounded-xl bg-zinc-900/60 border border-zinc-800 overflow-hidden">
        <div className="px-5 py-3.5 border-b border-zinc-800 flex items-center justify-between">
          <h3 className="text-sm font-medium text-white">Orders ({orders.length})</h3>
          <select
            value={statusFilter}
            onChange={(e) => setStatusFilter(e.target.value)}
            className="rounded-lg bg-zinc-950 border border-zinc-800 px-2.5 py-1 text-xs text-zinc-200"
          >
            <option value="">All Statuses</option>
            <option value="CONFIRMED">CONFIRMED</option>
            <option value="PAID">PAID</option>
            <option value="PENDING">PENDING</option>
            <option value="COMPENSATING">COMPENSATING</option>
            <option value="CANCELLED">CANCELLED</option>
          </select>
        </div>
        <div className="overflow-x-auto">
          <table className="w-full text-xs">
            <thead className="bg-zinc-950/60 text-zinc-400 text-left">
              <tr>
                <th className="px-4 py-2.5">Order #</th>
                <th className="px-4 py-2.5">Status</th>
                <th className="px-4 py-2.5">Items</th>
                <th className="px-4 py-2.5 text-right">Total</th>
                <th className="px-4 py-2.5">Reason</th>
                <th className="px-4 py-2.5 text-right">Payment</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-zinc-800/70">
              {orders.map((o) => (
                <tr key={o.id} className="hover:bg-zinc-800/30">
                  <td className="px-4 py-2.5 font-mono text-white">#{o.id}</td>
                  <td className="px-4 py-2.5"><StatusBadge value={o.status} /></td>
                  <td className="px-4 py-2.5 text-zinc-300">
                    {o.items.map((i) => `${i.quantity}× ${i.productName}`).join(', ')}
                  </td>
                  <td className="px-4 py-2.5 text-right font-mono tabular-nums text-white">{money(o.totalAmount)}</td>
                  <td className="px-4 py-2.5 font-mono text-rose-300">{o.failureReason ?? '—'}</td>
                  <td className="px-4 py-2.5 text-right">
                    <button
                      onClick={() => inspectPayment(o.id)}
                      className="text-emerald-400 hover:underline font-medium cursor-pointer"
                    >
                      Inspect / Refund
                    </button>
                  </td>
                </tr>
              ))}
              {orders.length === 0 && (
                <tr>
                  <td colSpan={6} className="px-4 py-8 text-center text-zinc-500">
                    No orders yet. Submit an order above to watch the Kafka saga execute.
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
