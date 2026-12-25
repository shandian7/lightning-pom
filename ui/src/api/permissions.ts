// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/** The caller's effective permission snapshot: pages/buttons for visibility and actions for the API. */

import { checkRecord } from './contract';
import { answered, call, classify, isFailure, jsonOrFail, type Failure } from './core';

export interface RoleRefView {
  id: string;
  slug: string;
  nameKey: string;
}

export interface ScopeView {
  kind: 'TENANT' | 'SELF' | 'CUSTOM';
  self: boolean;
  ids: string[];
}

export interface PermissionView {
  userId: string;
  tenantId: string;
  platformAdmin: boolean;
  roles: RoleRefView[];
  actions: string[];
  menus: string[];
  buttons: string[];
  scopes: Record<string, ScopeView>;
}

export async function readPermissions(): Promise<PermissionView | Failure> {
  const response = await call('/api/v1/me/permissions');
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
  return checkRecord<PermissionView>('PermissionView', body);
}

/** One entry of the backend's page/button catalog. Button entries name the action they require. */
export interface MenuView {
  code: string;
  kind: 'PAGE' | 'BUTTON' | string;
  parentCode: string | null;
  route: string | null;
  titleKey: string;
  actionCode: string | null;
  orderNo: number;
}

export async function listMenus(): Promise<MenuView[] | Failure> {
  const response = await call('/api/v1/menus');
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
  return (body as unknown[]).map((item) => checkRecord<MenuView>('MenuView', item));
}
