'use strict';

const elements = {
  banner: document.getElementById('connection-banner'),
  healthStatus: document.getElementById('health-status'),
  healthDot: document.getElementById('health-dot'),
  activeRooms: document.getElementById('active-rooms'),
  alertCount: document.getElementById('alert-count'),
  uptime: document.getElementById('uptime'),
  lastRefresh: document.getElementById('last-refresh'),
  roomCount: document.getElementById('room-count'),
  roomsBody: document.getElementById('rooms-body'),
  alertsList: document.getElementById('alerts-list')
};

const previousSequences = new Map();
let refreshInProgress = false;

async function fetchJson(path) {
  const response = await fetch(path, { headers: { Accept: 'application/json' }, cache: 'no-store' });
  if (!response.ok) {
    throw new Error(`Request failed with HTTP ${response.status}`);
  }
  return response.json();
}

function makeCell(value) {
  const cell = document.createElement('td');
  cell.textContent = value;
  return cell;
}

function formatRelativeTime(timestamp) {
  const parsedTimestamp = Date.parse(timestamp);
  if (!Number.isFinite(parsedTimestamp)) return 'unknown';
  const elapsed = Math.max(0, Date.now() - parsedTimestamp);
  const seconds = Math.floor(elapsed / 1000);
  if (seconds < 5) return 'just now';
  if (seconds < 60) return `${seconds}s ago`;
  return `${Math.floor(seconds / 60)}m ago`;
}

function renderRooms(payload) {
  const rooms = Array.isArray(payload.rooms) ? payload.rooms : [];
  elements.roomCount.textContent = `${rooms.length} room${rooms.length === 1 ? '' : 's'}`;
  elements.activeRooms.textContent = String(rooms.length);
  elements.roomsBody.replaceChildren();

  if (rooms.length === 0) {
    const row = document.createElement('tr');
    const empty = makeCell('No room data available.');
    empty.colSpan = 5;
    empty.className = 'empty-state';
    row.append(empty);
    elements.roomsBody.append(row);
    previousSequences.clear();
    return;
  }

  for (const room of rooms) {
    const row = document.createElement('tr');
    const knownStatus = ['NORMAL', 'WARNING', 'INCIDENT'].includes(room.status) ? room.status : 'NORMAL';
    const priorSequence = previousSequences.get(room.roomId);
    if (priorSequence !== undefined && priorSequence !== room.sequence) row.classList.add('changed');
    previousSequences.set(room.roomId, room.sequence);

    row.append(makeCell(String(room.roomId ?? '—')));
    row.append(makeCell(`${Number(room.temperature).toFixed(1)} °C`));
    row.append(makeCell(`${Number(room.occupancy).toFixed(0)}%`));
    const statusCell = document.createElement('td');
    const badge = document.createElement('span');
    badge.className = `status status-${knownStatus.toLowerCase()}`;
    badge.textContent = knownStatus;
    statusCell.append(badge);
    row.append(statusCell);
    row.append(makeCell(formatRelativeTime(room.lastUpdated)));
    elements.roomsBody.append(row);
  }
}

function renderAlerts(payload) {
  const alerts = Array.isArray(payload.alerts) ? payload.alerts : [];
  elements.alertCount.textContent = String(alerts.length);
  elements.alertsList.replaceChildren();
  if (alerts.length === 0) {
    const empty = document.createElement('li');
    empty.className = 'empty-state';
    empty.textContent = 'No alerts recorded.';
    elements.alertsList.append(empty);
    return;
  }

  for (const alert of alerts) {
    const item = document.createElement('li');
    item.className = 'alert-item';
    const type = ['WARNING', 'INCIDENT', 'ACK'].includes(alert.type) ? alert.type : 'WARNING';
    const badge = document.createElement('span');
    badge.className = `type-badge type-${type.toLowerCase()}`;
    badge.textContent = type;

    const content = document.createElement('div');
    content.className = 'alert-content';
    const message = document.createElement('p');
    message.className = 'alert-message';
    message.textContent = String(alert.message ?? '');
    const meta = document.createElement('p');
    meta.className = 'alert-meta';
    meta.textContent = `${String(alert.roomId ?? 'Unknown room')} · ${formatRelativeTime(alert.timestamp)}`;
    content.append(message, meta);

    const acknowledged = document.createElement('span');
    acknowledged.className = `ack-state${alert.acknowledged ? '' : ' pending'}`;
    acknowledged.textContent = alert.acknowledged ? 'Acknowledged' : 'Unacknowledged';
    item.append(badge, content, acknowledged);
    elements.alertsList.append(item);
  }
}

function renderHealth(health) {
  const isUp = health.status === 'UP';
  elements.healthStatus.textContent = isUp ? 'UP' : String(health.status ?? 'DOWN');
  elements.healthDot.className = `health-dot ${isUp ? 'up' : 'down'}`;
  elements.uptime.textContent = `${Number(health.uptimeSeconds) || 0}s`;
}

async function refresh() {
  if (refreshInProgress) return;
  refreshInProgress = true;
  try {
    const [rooms, alerts, health] = await Promise.all([
      fetchJson('/api/rooms'),
      fetchJson('/api/alerts?limit=20'),
      fetchJson('/api/health')
    ]);
    renderRooms(rooms);
    renderAlerts(alerts);
    renderHealth(health);
    elements.banner.hidden = true;
    elements.lastRefresh.textContent = new Date().toLocaleTimeString();
  } catch {
    elements.healthStatus.textContent = 'DOWN';
    elements.healthDot.className = 'health-dot down';
    elements.banner.hidden = false;
  } finally {
    refreshInProgress = false;
  }
}

refresh();
setInterval(refresh, 2000);
