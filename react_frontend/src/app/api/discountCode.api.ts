import { apiFetch } from "./apiClient";

const BASE = "/discount-code";

export type DiscountType = "PERCENT" | "ABSOLUTE";

export type DiscountCodeStatus = "INACTIVE" | "CONSUMED" | "EXPIRED" | "SCHEDULED" | "ACTIVE";

export type DiscountCode = {
  id: string;
  code: string;
  type: DiscountType;
  value: number;
  validFrom: string;
  validUntil: string;
  active: boolean;
  customerId: string | null;
  customerEmail: string | null;
  customerName: string | null;
  consumedAt: string | null;
  consumedByBookingId: string | null;
  status: DiscountCodeStatus;
};

export type MyDiscountCode = {
  code: string;
  type: DiscountType;
  value: number;
  validFrom: string;
  validUntil: string;
  status: "ACTIVE" | "SCHEDULED";
};

export type CreateDiscountCodeRequest = {
  code: string;
  type: DiscountType;
  value: number;
  validFrom: string;
  validUntil: string;
  active: boolean;
  customerEmail?: string;
};

export async function fetchMyDiscountCodes(): Promise<MyDiscountCode[]> {
  return apiFetch<MyDiscountCode[]>(`${BASE}/mine`);
}

export async function fetchDiscountCodes(): Promise<DiscountCode[]> {
  return apiFetch<DiscountCode[]>(BASE);
}

export async function createDiscountCode(payload: CreateDiscountCodeRequest): Promise<DiscountCode> {
  return apiFetch<DiscountCode>(BASE, { method: "POST", body: payload });
}

export async function deleteDiscountCode(id: string): Promise<void> {
  await apiFetch<void>(`${BASE}/${id}`, { method: "DELETE" });
}
