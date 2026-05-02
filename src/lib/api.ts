import { Vendor, DashboardStats, AIRecommendation } from "./types";
import { mockVendors, mockEmailDraft } from "./mockData";

const API_BASE = process.env.NEXT_PUBLIC_API_BASE_URL || "http://localhost:8080";

/**
 * Form request payload — matches backend FormRequest.java
 * Backend: POST /api/form-request
 */
export interface FormRequestPayload {
  sector: string;
  equipmentType: string;
  priorityCountries: string;
  budgetRequirements: string;
  compliance: string;
}

/**
 * Email request payload — matches backend EmailRequest.java
 * Backend: POST /api/write-email
 */
export interface EmailRequestPayload {
  recipientEmailAddressList: string;
  instructions: string;
  pastTemplateStructure: string;
}

/**
 * Search response — matches backend SearchResponse.java
 * Backend returns: { topVendorList: VendorEntry[], summary: string }
 */
export interface SearchResponsePayload {
  topVendorList: Vendor[];
  summary: string | null;
}

/**
 * Submit procurement form to backend
 * Backend: POST /api/form-request → returns SearchResponse
 * Falls back to mock data if backend is unreachable.
 */
export async function submitFormRequest(
  request: FormRequestPayload
): Promise<SearchResponsePayload> {
  try {
    const res = await fetch(`${API_BASE}/api/form-request`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(request),
    });
    if (!res.ok) throw new Error(`Backend returned ${res.status}`);
    return res.json();
  } catch (err) {
    console.warn("Backend unreachable, falling back to mock data:", err);
    await new Promise((resolve) => setTimeout(resolve, 1500));
    return { topVendorList: mockVendors, summary: null };
  }
}

/**
 * Send outreach email to vendor
 * Backend: POST /api/write-email → accepts EmailRequest
 * Falls back to mock success if backend is unreachable.
 */
export async function sendVendorEmail(
  payload: EmailRequestPayload
): Promise<{ success: boolean }> {
  try {
    const res = await fetch(`${API_BASE}/api/write-email`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(payload),
    });
    if (!res.ok) throw new Error(`Backend returned ${res.status}`);
    return { success: true };
  } catch (err) {
    console.warn("Backend unreachable, falling back to mock:", err);
    await new Promise((resolve) => setTimeout(resolve, 1000));
    return { success: true };
  }
}

export function getDefaultEmailDraft(): string {
  return mockEmailDraft;
}

/**
 * Compute stats from a vendor list dynamically
 */
export function computeStats(vendors: Vendor[]): DashboardStats {
  const total = vendors.length;
  const ratings = vendors
    .map((v) => parseFloat((v.ratings || "0").replace("/5", "")))
    .filter((r) => r > 0);
  const avg = ratings.length > 0
    ? (ratings.reduce((a, b) => a + b, 0) / ratings.length).toFixed(1) + "/5"
    : "—";
  const top = vendors.length > 0 ? (vendors[0].matchName || "Unknown") : "—";
  return { totalVendors: total, avgRating: avg, topMatch: top };
}

/**
 * Pick the best vendor as AI recommendation
 */
export function computeRecommendation(vendors: Vendor[]): AIRecommendation | null {
  if (vendors.length === 0) return null;
  // Pick the first vendor (highest ranked by backend)
  const best = vendors[0];
  const rating = parseFloat((best.ratings || "0").replace("/5", ""));
  const confidence = Math.min(99, Math.round(rating * 20));
  return {
    vendorName: best.matchName || "Unknown",
    reasoning: `${best.matchName} is the top-ranked result from our AI search based on your requirements. ${best.complianceDetails || ""}`,
    confidenceScore: confidence,
  };
}
