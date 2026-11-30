/* 
 * Copyright (c) SKU LIKELION 
 */
package com.skulikelion.festival.domain.statistics.repository.projection;

/** 매출 총계 네이티브 쿼리 결과. (LLD-0009 3.5) */
public interface SalesSummaryRow {

  Long getTotalOrders();

  Long getTotalSales();
}
