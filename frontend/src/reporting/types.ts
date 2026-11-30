import type { Money } from "../types";

// Matches ProductSales.kt on the server
export type ProductSales = { productId: string; sku: string; name: string; unitsSold: number; revenue: Money };

// Matches SalesSummary.kt on the server
export type SalesSummary = { orders: number; revenue: Money };
