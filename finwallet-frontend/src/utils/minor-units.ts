import type { LiveMinorUnits } from "@/types";

export const MAX_SAFE_SEN = BigInt(Number.MAX_SAFE_INTEGER);
export const MAX_SEN = 9_223_372_036_854_775_807n;

export function isLargeSen(value: string): boolean {
  return /^[1-9]\d{15,18}$/.test(value) && BigInt(value) > MAX_SAFE_SEN && BigInt(value) <= MAX_SEN;
}

export function encodeSen(value: bigint): LiveMinorUnits {
  return value <= MAX_SAFE_SEN ? Number(value) : value.toString();
}

export function exactSen(value: LiveMinorUnits): bigint {
  if (typeof value === "number" ? !Number.isSafeInteger(value) : !isLargeSen(value)) {
    throw new RangeError("Unsupported monetary value.");
  }
  return BigInt(value);
}
