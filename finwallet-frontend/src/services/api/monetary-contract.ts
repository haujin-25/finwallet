import { z } from "zod";
import { isLargeSen } from "@/utils/minor-units";

const exactLargeSen = z.string().refine(isLargeSen);
const safeSen = z.number().int().safe();

export const walletSen = z.union([safeSen.nonnegative(), exactLargeSen]);
export const positiveSen = z.union([safeSen.positive(), exactLargeSen]);

const monetaryFields = new Set(["amount", "balance", "reservedBalance", "availableBalance"]);

export function parseSpringJson(text: string): unknown {
  // The source token is needed because JSON.parse can round a fractional token to a safe integer.
  return JSON.parse(text, (key: string, value: unknown, context?: { source?: string }) => {
    if (monetaryFields.has(key) && typeof value === "number") {
      if (
        !context?.source ||
        !/^(?:0|[1-9]\d*)$/.test(context.source) ||
        !Number.isSafeInteger(value)
      ) {
        throw new TypeError("Unsupported monetary value.");
      }
    }
    return value;
  });
}
