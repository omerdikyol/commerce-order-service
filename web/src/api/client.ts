export interface AuthSession {
  accessToken: string;
  refreshToken: string;
  userId: number;
  username: string;
  role: 'USER' | 'ADMIN';
}

export interface Product {
  id: number;
  name: string;
  description: string;
  price: number;
  stockQuantity: number;
}

export interface OrderItem {
  id: number;
  productId: number;
  productName: string;
  quantity: number;
  priceAtPurchase: number;
}

export interface Order {
  id: number;
  orderDate: string;
  status: 'PENDING' | 'PAID' | 'CONFIRMED' | 'COMPENSATING' | 'PROCESSING' | 'SHIPPED' | 'DELIVERED' | 'CANCELLED';
  totalAmount: number;
  failureReason?: string | null;
  items: OrderItem[];
}

export interface PageResponse<T> {
  content: T[];
  totalElements: number;
  totalPages: number;
  number: number;
  size: number;
}

export interface LedgerEntry {
  id: number;
  transactionId: number;
  referenceType: string;
  referenceId: string;
  direction: 'DEBIT' | 'CREDIT';
  amount: number;
  description: string;
  createdAt: string;
}

export interface Wallet {
  accountId: number;
  accountCode: string;
  currency: string;
  balance: number;
  recentEntries: LedgerEntry[];
}

export interface FxRate {
  id: number;
  baseCurrency: string;
  quoteCurrency: string;
  rate: number;
  updatedAt: string;
}

export interface FxExchangeResponse {
  idempotencyKey: string;
  fromCurrency: string;
  toCurrency: string;
  debitedAmount: number;
  creditedAmount: number;
  appliedRate: number;
  sourceLedgerTxId: number;
  targetLedgerTxId: number;
  sourceWalletBalance: number;
  targetWalletBalance: number;
}

export interface Payment {
  id: number;
  orderId: number;
  status: 'AUTHORIZED' | 'CAPTURED' | 'PARTIALLY_REFUNDED' | 'REFUNDED' | 'VOIDED' | 'FAILED';
  authorizedAmount: number;
  capturedAmount: number;
  refundedAmount: number;
  currency: string;
  authLedgerTxId?: number;
  captureLedgerTxId?: number;
  failureReason?: string | null;
  createdAt: string;
  updatedAt: string;
  refunds: Array<{
    id: number;
    idempotencyKey: string;
    amount: number;
    reason?: string;
    ledgerTxId: number;
    createdAt: string;
  }>;
}

export interface ReconciliationReport {
  balanced: boolean;
  unbalancedTransactions: number;
  driftedAccounts: number;
  negativeRestrictedAccounts: number;
  globalNetBalance: number;
  checkedAt: string;
}

export interface TrialBalance {
  balanced: boolean;
  totalDebits: number;
  totalCredits: number;
  netBalance: number;
  generatedAt: string;
  accounts: Array<{
    accountId: number;
    code: string;
    accountType: string;
    currency: string;
    balance: number;
  }>;
}

export interface WebhookEndpoint {
  id: number;
  url: string;
  signingSecret: string;
  subscribedEvents: string;
  active: boolean;
  consecutiveFailures: number;
  createdAt: string;
}

export interface WebhookDelivery {
  id: string;
  endpointId: number;
  eventId: string;
  eventType: string;
  payload: string;
  status: 'PENDING' | 'DELIVERED' | 'FAILED';
  attemptCount: number;
  lastHttpStatus?: number | null;
  lastError?: string | null;
  createdAt: string;
  deliveredAt?: string | null;
}

export interface OutboxEvent {
  id: string;
  aggregateType: string;
  aggregateId: string;
  topic: string;
  eventType: string;
  status: 'PENDING' | 'PUBLISHED' | 'DEAD_LETTER';
  retryCount: number;
  lastError?: string | null;
  createdAt: string;
}

export interface AuditLog {
  id: number;
  actorUserId?: number | null;
  action: string;
  resourceType: string;
  resourceId: string;
  traceId?: string | null;
  requestId?: string | null;
  metadata?: string | null;
  createdAt: string;
}

const SESSION_KEY = 'commerce_control_plane_session';

export function loadSession(): AuthSession | null {
  try {
    const raw = localStorage.getItem(SESSION_KEY);
    return raw ? (JSON.parse(raw) as AuthSession) : null;
  } catch {
    return null;
  }
}

export function saveSession(session: AuthSession | null) {
  if (!session) {
    localStorage.removeItem(SESSION_KEY);
  } else {
    localStorage.setItem(SESSION_KEY, JSON.stringify(session));
  }
}

export class ApiError extends Error {
  status: number;
  constructor(status: number, message: string) {
    super(message);
    this.status = status;
  }
}

async function request<T>(
  path: string,
  options: RequestInit = {},
  token?: string,
  extraHeaders?: Record<string, string>,
): Promise<T> {
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    ...extraHeaders,
  };
  if (token) {
    headers['Authorization'] = `Bearer ${token}`;
  }
  const res = await fetch(path, { ...options, headers });
  if (res.status === 204) {
    return undefined as T;
  }
  const text = await res.text();
  let json: unknown = null;
  try {
    json = text ? JSON.parse(text) : null;
  } catch {
    json = null;
  }
  if (!res.ok) {
    const rawMsg =
      json && typeof json === 'object' && 'message' in json
        ? String((json as { message: unknown }).message)
        : '';
    const msg = rawMsg || `Request failed (${res.status})`;
    throw new ApiError(res.status, msg);
  }
  return json as T;
}

export const api = {
  loginDemo: () => request<AuthSession>('/api/auth/demo', { method: 'POST' }),
  login: (username: string, password: string) =>
    request<AuthSession>('/api/auth/login', { method: 'POST', body: JSON.stringify({ username, password }) }),
  register: (username: string, email: string, password: string) =>
    request<{ message: string }>('/api/auth/register', {
      method: 'POST',
      body: JSON.stringify({ username, email, password }),
    }),

  listProducts: (token: string) => request<Product[]>('/api/products', {}, token),

  getWallet: (token: string, currency = 'USD') =>
    request<Wallet>(`/api/wallet?currency=${encodeURIComponent(currency)}`, {}, token),
  topUpWallet: (token: string, amount: number, description: string, idempotencyKey: string) =>
    request<Wallet>(
      '/api/wallet/topup',
      { method: 'POST', body: JSON.stringify({ amount, description }) },
      token,
      { 'Idempotency-Key': idempotencyKey },
    ),
  listFxRates: (token: string) => request<FxRate[]>('/api/wallet/fx-rates', {}, token),
  exchangeFx: (token: string, fromCurrency: string, toCurrency: string, amount: number, idempotencyKey: string) =>
    request<FxExchangeResponse>(
      '/api/wallet/exchange',
      { method: 'POST', body: JSON.stringify({ fromCurrency, toCurrency, amount }) },
      token,
      { 'Idempotency-Key': idempotencyKey },
    ),

  createOrder: (
    token: string,
    items: Array<{ productId: number; quantity: number }>,
    idempotencyKey: string,
  ) =>
    request<Order>(
      '/api/orders',
      { method: 'POST', body: JSON.stringify({ items }) },
      token,
      idempotencyKey ? { 'Idempotency-Key': idempotencyKey } : undefined,
    ),
  listOrdersPaged: (token: string, status?: string, page = 0, size = 20) => {
    const params = new URLSearchParams({ page: String(page), size: String(size) });
    if (status) params.set('status', status);
    return request<PageResponse<Order>>(`/api/orders/paged?${params.toString()}`, {}, token);
  },
  getPayment: (token: string, orderId: number) =>
    request<Payment>(`/api/orders/${orderId}/payment`, {}, token),
  refundOrder: (token: string, orderId: number, amount: number, reason: string, idempotencyKey: string) =>
    request<Payment>(
      `/api/orders/${orderId}/refund`,
      { method: 'POST', body: JSON.stringify({ amount, reason }) },
      token,
      { 'Idempotency-Key': idempotencyKey },
    ),

  reconcile: (token: string) => request<ReconciliationReport>('/api/admin/ledger/reconcile', {}, token),
  trialBalance: (token: string) => request<TrialBalance>('/api/admin/ledger/trial-balance', {}, token),

  listWebhooks: (token: string) => request<WebhookEndpoint[]>('/api/webhooks', {}, token),
  createWebhook: (token: string, url: string, events: string[]) =>
    request<WebhookEndpoint>('/api/webhooks', { method: 'POST', body: JSON.stringify({ url, events }) }, token),
  deleteWebhook: (token: string, id: number) =>
    request<void>(`/api/webhooks/${id}`, { method: 'DELETE' }, token),
  listWebhookDeliveries: (token: string, id: number) =>
    request<WebhookDelivery[]>(`/api/webhooks/${id}/deliveries`, {}, token),

  outboxStats: (token: string) =>
    request<{ pending: number; published: number; deadLetter: number }>('/api/admin/outbox/stats', {}, token),
  outboxDeadLetter: (token: string) => request<OutboxEvent[]>('/api/admin/outbox/dead-letter', {}, token),
  replayOutbox: (token: string, eventId: string) =>
    request<OutboxEvent>(`/api/admin/outbox/${eventId}/replay`, { method: 'POST' }, token),
  listAuditLogs: (token: string) => request<PageResponse<AuditLog>>('/api/admin/audit-logs?size=50', {}, token),
};
