// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import { readPermissions, type Failure, type PermissionView } from '../api/api';

/**
 * The console's view of the server's effective permission snapshot. Menu visibility is UX only: every route
 * is still guarded on the control plane, and a hidden or stale menu item can never become an authorization.
 * Inside a provider, no permissions means no access: loading/error is a gate, not an all-visible fallback.
 */
export interface PermissionState {
  permissions: PermissionView | null;
  loaded: boolean;
  failed: boolean;
  /** The refused read behind `failed`, kept whole so the shell can show the reason and offer a retry. */
  failure: Failure | null;
  can: (action: string) => boolean;
  canMenu: (code: string) => boolean;
  canButton: (code: string) => boolean;
  reload: () => Promise<void>;
}

// Outside a provider nothing is granted: a screen mounted without one fails closed, the same direction as
// "no permissions means no access" inside a provider. The server guards every route regardless; this only
// keeps the UX from offering buttons a stray mount could never exercise.
const FALLBACK: PermissionState = {
  permissions: null,
  loaded: false,
  failed: false,
  failure: null,
  can: () => false,
  canMenu: () => false,
  canButton: () => false,
  reload: async () => {},
};

const PermissionContext = createContext<PermissionState>(FALLBACK);

export function PermissionProvider(props: {
  children: ReactNode;
  tenant: string;
  loader?: () => Promise<PermissionView | Failure>;
}) {
  const { tenant, loader = readPermissions } = props;
  const [permissions, setPermissions] = useState<PermissionView | null>(null);
  const [loaded, setLoaded] = useState(false);
  const [failed, setFailed] = useState(false);
  const [failure, setFailure] = useState<Failure | null>(null);
  // Answers that arrive after this provider has left the tree must not write into it; the flag is
  // flipped by the one effect below, so both the mount read and an operator's reload share the guard.
  const mountedRef = useRef(true);
  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const apply = useCallback((answer: PermissionView | Failure) => {
    if ('kind' in answer) {
      setPermissions(null);
      setFailure(answer);
      setFailed(true);
    } else {
      setPermissions(answer);
      setFailure(null);
      setFailed(false);
    }
    setLoaded(true);
  }, []);

  /** The one fetch-and-settle path. `isLive` lets a caller whose answer has gone stale bow out. */
  const load = useCallback(
    async (isLive: () => boolean = () => mountedRef.current) => {
      try {
        const answer = await loader();
        if (!isLive()) {
          return;
        }
        apply(answer);
      } catch {
        if (!isLive()) {
          return;
        }
        // A loader that throws is the same fact as one that answers a Failure, so it becomes the sentence
        // the console's alert region can show rather than a bare flag.
        apply({ kind: 'unknown', code: null, message: { key: 'permission.unavailable' } });
      }
    },
    [apply, loader],
  );

  const reload = useCallback(async () => {
    setLoaded(false);
    await load();
  }, [load]);

  useEffect(() => {
    let live = true;
    setLoaded(false);
    setPermissions(null);
    setFailed(false);
    void load(() => live);
    return () => {
      live = false;
    };
  }, [load, tenant]);

  const value = useMemo<PermissionState>(
    () => ({
      permissions,
      loaded,
      failed,
      failure,
      can: (action) => permissions?.actions.includes(action) ?? false,
      canMenu: (code) => permissions?.menus.includes(code) ?? false,
      canButton: (code) => permissions?.buttons.includes(code) ?? false,
      reload,
    }),
    [failed, failure, loaded, permissions, reload],
  );

  return <PermissionContext.Provider value={value}>{props.children}</PermissionContext.Provider>;
}

export function usePermissions(): PermissionState {
  return useContext(PermissionContext);
}

/** A page/button gate that renders nothing (or its fallback) when the snapshot says no. */
export function Can(props: {
  action?: string;
  menu?: string;
  button?: string;
  fallback?: ReactNode;
  children: ReactNode;
}) {
  const permissions = usePermissions();
  const allowed = props.action
    ? permissions.can(props.action)
    : props.button
      ? permissions.canButton(props.button)
      : props.menu
        ? permissions.canMenu(props.menu)
        : true;
  return <>{allowed ? props.children : (props.fallback ?? null)}</>;
}
