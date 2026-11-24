/**
 * The Swarm console against one machine's manager: the three read lists, the service writes, the cluster
 * and node actions, and the two followed log streams. Every route here is one the backend slices guard;
 * the failure four-state (SWARM_UNAVAILABLE / SWARM_REJECTED / 403 / no session) travels as the same
 * `Failure` every other domain classifies.
 */

import {
  answered,
  call,
  classify,
  isFailure,
  jsonOrFail,
  noContent,
  post,
  unreachableFailure,
  write,
  type Failure,
} from './core';
import { checkRecord, requestBody } from './contract';
import { parseLogLine, type LogStreamEvent } from './docker';
import type { ApiCallPath } from './routes';

export interface SwarmNodeView {
  id: string;
  name: string;
  address: string;
  state: string;
  role: string;
  availability: string;
}

export interface SwarmServicePolicy {
  failureAction: 'PAUSE' | 'CONTINUE' | 'ROLLBACK' | null;
  order: 'STOP_FIRST' | 'START_FIRST' | null;
  parallelism: number | null;
  delay: number | null;
  maxFailureRatio: number | null;
  monitor: number | null;
}

/** The whole spec the edit drawer round-trips; the groups the drawer does not show ride through unchanged. */
export interface SwarmServiceSpec {
  name: string;
  mode: 'REPLICATED' | 'GLOBAL';
  replicas: number;
  image: string;
  hostname: string | null;
  args: string[];
  command: string[];
  env: string[];
  volumes: {
    source: string;
    target: string;
    type: 'BIND' | 'VOLUME' | 'TMPFS';
    readOnly: boolean;
  }[];
  resources: {
    limits: { nanoCpus: number; memoryBytes: number } | null;
    reservations: { nanoCpus: number; memoryBytes: number } | null;
  } | null;
  endpoint: {
    resolutionMode: 'VIP' | 'DNSRR';
    ports: {
      targetPort: number;
      publishedPort: number;
      protocol: 'TCP' | 'UDP' | 'SCTP';
      publishMode: 'INGRESS' | 'HOST';
    }[];
  } | null;
  update: SwarmServicePolicy | null;
  rollback: SwarmServicePolicy | null;
}

export interface SwarmServiceView {
  id: string;
  name: string;
  image: string;
  mode: string;
  replicas: number;
  spec: SwarmServiceSpec | null;
  version: number | null;
}

export interface SwarmTaskView {
  id: string;
  name: string;
  serviceId: string;
  nodeId: string;
  desiredState: string;
  state: string;
}

export interface SwarmServiceUpserted {
  id: string;
  created: boolean;
}

async function listRows<T>(
  path: ApiCallPath,
  record: Parameters<typeof checkRecord>[0],
): Promise<{ rows: T[]; truncated: boolean } | Failure> {
  const response = await call(path);
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const parsed = await jsonOrFail(response);
  if (isFailure(parsed)) {
    return parsed;
  }
  const rows = parsed as T[];
  const truncated = response.headers.get('X-LightningPom-Truncated') === 'true';
  return { rows: rows.map((row) => checkRecord<T>(record, row)), truncated };
}

export async function listSwarmNodes(
  agentId: string,
): Promise<{ rows: SwarmNodeView[]; truncated: boolean } | Failure> {
  return listRows<SwarmNodeView>(`/api/v1/agents/${agentId}/docker/swarm/nodes`, 'NodeView');
}

export async function listSwarmServices(
  agentId: string,
): Promise<{ rows: SwarmServiceView[]; truncated: boolean } | Failure> {
  return listRows<SwarmServiceView>(
    `/api/v1/agents/${agentId}/docker/swarm/services`,
    'ServiceView',
  );
}

export async function listSwarmTasks(
  agentId: string,
): Promise<{ rows: SwarmTaskView[]; truncated: boolean } | Failure> {
  return listRows<SwarmTaskView>(`/api/v1/agents/${agentId}/docker/swarm/tasks`, 'TaskView');
}

export async function createSwarmService(
  agentId: string,
  spec: SwarmServiceSpec,
): Promise<SwarmServiceUpserted | Failure> {
  const response = await post(
    `/api/v1/agents/${agentId}/docker/swarm/services`,
    requestBody('UpsertRequest', { version: 0, spec }),
  );
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return checkRecord<SwarmServiceUpserted>('ServiceUpsertedView', body);
}

export async function updateSwarmService(
  agentId: string,
  serviceId: string,
  version: number,
  spec: SwarmServiceSpec,
): Promise<SwarmServiceUpserted | Failure> {
  const response = await write(
    'PUT',
    `/api/v1/agents/${agentId}/docker/swarm/services/${serviceId}`,
    requestBody('UpsertRequest', { version, spec }),
  );
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return checkRecord<SwarmServiceUpserted>('ServiceUpsertedView', body);
}

export async function removeSwarmService(
  agentId: string,
  serviceId: string,
  confirmName: string,
): Promise<true | Failure> {
  return noContent(
    await post(
      `/api/v1/agents/${agentId}/docker/swarm/services/${serviceId}/remove`,
      requestBody('RemoveRequest', { confirmName }),
    ),
  );
}

export async function updateSwarmServiceImage(
  agentId: string,
  serviceId: string,
  image: string,
  version: number,
): Promise<true | Failure> {
  return noContent(
    await post(
      `/api/v1/agents/${agentId}/docker/swarm/services/${serviceId}/image`,
      requestBody('ImageRequest', { image, version }),
    ),
  );
}

export async function initSwarm(
  agentId: string,
  body: {
    confirmInit: boolean;
    listenAddr?: string;
    advertiseAddr?: string;
    force?: boolean;
  },
): Promise<true | Failure> {
  return noContent(
    await post(`/api/v1/agents/${agentId}/docker/swarm/init`, requestBody('InitRequest', body)),
  );
}

export async function joinSwarm(
  agentId: string,
  body: {
    confirmJoin: boolean;
    remoteAddrs: string[];
    joinToken: string;
    listenAddr?: string;
    advertiseAddr?: string;
  },
): Promise<true | Failure> {
  return noContent(
    await post(`/api/v1/agents/${agentId}/docker/swarm/join`, requestBody('JoinRequest', body)),
  );
}

export async function leaveSwarm(
  agentId: string,
  confirmSwarmId: string,
  force: boolean,
): Promise<true | Failure> {
  return noContent(
    await post(
      `/api/v1/agents/${agentId}/docker/swarm/leave`,
      requestBody('LeaveRequest', { confirmSwarmId, force }),
    ),
  );
}

export async function removeSwarmNode(
  agentId: string,
  nodeId: string,
  confirmNodeId: string,
): Promise<true | Failure> {
  return noContent(
    await post(
      `/api/v1/agents/${agentId}/docker/swarm/nodes/${nodeId}/remove`,
      requestBody('NodeRemoveRequest', { confirmNodeId }),
    ),
  );
}

export async function updateSwarmNode(
  agentId: string,
  nodeId: string,
  body: { availability?: string; role?: string },
): Promise<true | Failure> {
  return noContent(
    await write(
      'PUT',
      `/api/v1/agents/${agentId}/docker/swarm/nodes/${nodeId}`,
      requestBody('NodeUpdateRequest', body),
    ),
  );
}

/** Follows one service's or task's log; the terminal arrives in the body, not as a status line. */
export async function openSwarmLogStream(
  agentId: string,
  target: 'service' | 'task',
  targetId: string,
  tail: number,
  follow: boolean,
  signal: AbortSignal,
  onEvent: (event: LogStreamEvent) => void,
): Promise<Failure | null> {
  const response = await call(
    `/api/v1/agents/${agentId}/docker/swarm/${target}s/${targetId}/logs?tail=${tail}&follow=${follow}`,
    { signal },
    { timeoutMillis: 0 },
  );
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok || response.body === null) {
    return classify(response, await answered(response));
  }
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) {
        break;
      }
      buffer += decoder.decode(value, { stream: true });
      let newline = buffer.indexOf('\n');
      while (newline >= 0) {
        const line = buffer.slice(0, newline).trim();
        buffer = buffer.slice(newline + 1);
        const event = parseLogLine(line);
        if (event !== null) {
          onEvent(event);
        }
        newline = buffer.indexOf('\n');
      }
    }
  } catch (error) {
    // An aborted read is the caller closing the drawer, not a failure the operator needs to see.
    if (signal.aborted) {
      return null;
    }
    return unreachableFailure(error);
  }
  const rest = (buffer + decoder.decode()).trim();
  if (rest.length > 0) {
    const event = parseLogLine(rest);
    if (event !== null) {
      onEvent(event);
    }
  }
  return null;
}
