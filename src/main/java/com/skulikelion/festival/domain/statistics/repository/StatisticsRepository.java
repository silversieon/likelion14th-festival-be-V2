/* 
 * Copyright (c) SKU LIKELION 
 */
package com.skulikelion.festival.domain.statistics.repository;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import com.skulikelion.festival.domain.order.entity.Order;
import com.skulikelion.festival.domain.statistics.repository.projection.BoothSalesRow;
import com.skulikelion.festival.domain.statistics.repository.projection.DailySalesRow;
import com.skulikelion.festival.domain.statistics.repository.projection.HourlySalesRow;
import com.skulikelion.festival.domain.statistics.repository.projection.MenuSalesRow;
import com.skulikelion.festival.domain.statistics.repository.projection.SalesSummaryRow;

/**
 * 운영진 통계 조회 전용 Repository 입니다.
 *
 * <p>저장할 것이 없어 {@code JpaRepository}가 아니라 최상위 {@link Repository}를 쓴다. 집계 대상은 항상 {@code COMPLETED}
 * 주문이며 기준 시각은 {@code completed_at}이다. 순위는 MySQL 8 윈도 함수({@code ROW_NUMBER})로 매긴다. (LLD-0005 8.1)
 *
 * <p>부스·메뉴 매출 순위는 원본 주문을 다시 집계하지 않고 주문 완료 시점에 쌓아 둔 사전 집계 테이블({@code booth_sales_summary}, {@code
 * menu_sales_summary})을 읽는다. (ADR-0006, LLD-0008 8.1)
 *
 * <p>매출 총계·일별·시간대별은 완료 시각을 시 단위로 묶은 {@code hourly_sales_summary}를 읽는다. 서비스가 넘기는 기간 경계는 항상 자정이므로 시
 * 버킷 범위와 완료 시각 범위가 같은 주문을 고른다. (ADR-0007, LLD-0009 8.1)
 *
 * <p>검색어 인자는 서비스에서 LIKE 이스케이프(문자 {@code !})를 마친 값이다.
 *
 * @since 2026.10.10
 */
public interface StatisticsRepository extends Repository<Order, Long> {

  @Query(
      value =
          """
          SELECT COALESCE(SUM(h.order_count), 0) AS totalOrders,
                 COALESCE(SUM(h.total_sales), 0) AS totalSales
          FROM hourly_sales_summary h
          """,
      nativeQuery = true)
  SalesSummaryRow findSalesSummary();

  @Query(
      value =
          """
          SELECT DATE(h.sales_hour) AS salesDate,
                 COALESCE(SUM(h.total_sales), 0) AS totalSales,
                 COALESCE(SUM(h.order_count), 0) AS orderCount
          FROM hourly_sales_summary h
          WHERE h.sales_hour >= :startAt
            AND h.sales_hour < :endAt
          GROUP BY DATE(h.sales_hour)
          ORDER BY salesDate
          """,
      nativeQuery = true)
  List<DailySalesRow> findDailySales(
      @Param("startAt") LocalDateTime startAt, @Param("endAt") LocalDateTime endAt);

  /** {@code startAt}·{@code endAt}이 모두 null이면 전체 기간을 집계한다. */
  @Query(
      value =
          """
          SELECT HOUR(h.sales_hour) AS salesHour,
                 COALESCE(SUM(h.total_sales), 0) AS totalSales,
                 COALESCE(SUM(h.order_count), 0) AS orderCount
          FROM hourly_sales_summary h
          WHERE HOUR(h.sales_hour) >= 11
            AND (:startAt IS NULL OR h.sales_hour >= :startAt)
            AND (:endAt IS NULL OR h.sales_hour < :endAt)
          GROUP BY HOUR(h.sales_hour)
          ORDER BY salesHour
          """,
      nativeQuery = true)
  List<HourlySalesRow> findHourlySales(
      @Param("startAt") LocalDateTime startAt, @Param("endAt") LocalDateTime endAt);

  /**
   * 완료 주문이 있는 부스만 매출 순위대로 {@code limit}개. 정렬 인덱스에서 {@code limit}행만 먼저 자르고 그 행에만 순위를 매긴다 — 전체 부스에
   * 순위를 매기지 않는다.
   */
  @Query(
      value =
          """
          SELECT ROW_NUMBER() OVER (ORDER BY t.total_sales DESC, t.booth_id ASC) AS salesRank,
                 t.booth_id AS boothId,
                 u.name AS universityName,
                 d.name AS departmentName,
                 t.total_sales AS totalSales,
                 t.order_count AS orderCount,
                 t.total_quantity AS totalQuantity
          FROM (
            SELECT booth_id, total_sales, order_count, total_quantity
            FROM booth_sales_summary
            WHERE order_count > 0
            ORDER BY total_sales DESC, booth_id ASC
            LIMIT :limit
          ) t
          JOIN booth b ON b.id = t.booth_id
          JOIN departments d ON d.id = b.department_id
          JOIN universities u ON u.id = d.university_id
          ORDER BY salesRank
          """,
      nativeQuery = true)
  List<BoothSalesRow> findTopBoothSales(@Param("limit") int limit);

  /**
   * 순위를 전체 부스 기준으로 먼저 매긴 뒤 검색 조건(접두 일치)으로 거른다. {@code boothName}이 null이면 학교 조건만 건다. 순위가 유일하므로
   * {@code lastRank} 다음부터 {@code limit}개를 읽는다. {@code lastRank}가 null이면 첫 페이지다. (LLD-0007 8.1)
   */
  @Query(
      value =
          RANKED_BOOTH_SALES
              + """
              WHERE ranked.universityName LIKE CONCAT(:universityName, '%') ESCAPE '!'
                AND (:boothName IS NULL OR ranked.departmentName LIKE CONCAT(:boothName, '%') ESCAPE '!')
                AND (:lastRank IS NULL OR ranked.salesRank > :lastRank)
              ORDER BY ranked.salesRank
              LIMIT :limit
              """,
      nativeQuery = true)
  List<BoothSalesRow> searchBoothSales(
      @Param("universityName") String universityName,
      @Param("boothName") String boothName,
      @Param("lastRank") Long lastRank,
      @Param("limit") int limit);

  /**
   * 순위는 부스 안에서 매긴다(PARTITION BY 부스). 부스 단위로 거르므로 WHERE가 순위를 바꾸지 않는다.
   *
   * <p>순위는 윈도 함수 결과라 같은 SELECT의 WHERE에서 쓸 수 없으므로, 순위를 매긴 결과를 감싼 바깥 쿼리에서 정렬 키 {@code (학교명, 학과명, 부스
   * id, 순위)}로 커서 다음부터 {@code limit}개를 읽는다. 커서 값이 null이면 첫 페이지다. (LLD-0007 8.1)
   */
  @Query(
      value =
          """
          SELECT r.* FROM (
          SELECT ROW_NUMBER() OVER (
                   PARTITION BY b.id
                   ORDER BY COALESCE(s.quantity, 0) DESC, COALESCE(s.sales, 0) DESC, bm.id ASC
                 ) AS menuRank,
                 b.id AS boothId,
                 bm.id AS boothMenuId,
                 u.name AS universityName,
                 d.name AS departmentName,
                 bm.name_ko AS menuName,
                 COALESCE(s.quantity, 0) AS quantity,
                 COALESCE(s.sales, 0) AS sales
          FROM booth_menu bm
          JOIN booth b ON b.id = bm.booth_id
          JOIN departments d ON d.id = b.department_id
          JOIN universities u ON u.id = d.university_id
          LEFT JOIN menu_sales_summary s ON s.booth_menu_id = bm.id
          WHERE u.name LIKE CONCAT(:universityName, '%') ESCAPE '!'
            AND (:boothName IS NULL OR d.name LIKE CONCAT(:boothName, '%') ESCAPE '!')
          ) r
          WHERE :lastBoothId IS NULL
             OR (r.universityName, r.departmentName, r.boothId, r.menuRank)
                > (:lastUniversityName, :lastDepartmentName, :lastBoothId, :lastMenuRank)
          ORDER BY r.universityName, r.departmentName, r.boothId, r.menuRank
          LIMIT :limit
          """,
      nativeQuery = true)
  List<MenuSalesRow> findBoothMenuRanking(
      @Param("universityName") String universityName,
      @Param("boothName") String boothName,
      @Param("lastUniversityName") String lastUniversityName,
      @Param("lastDepartmentName") String lastDepartmentName,
      @Param("lastBoothId") Long lastBoothId,
      @Param("lastMenuRank") Long lastMenuRank,
      @Param("limit") int limit);

  @Query(
      value =
          """
          SELECT ROW_NUMBER() OVER (ORDER BY s.quantity DESC, s.sales DESC, s.booth_menu_id ASC) AS menuRank,
          """
              + TOP_MENU_COLUMNS
              + """
              FROM (
                SELECT booth_menu_id, quantity, sales
                FROM menu_sales_summary
                WHERE quantity > 0
                ORDER BY quantity DESC, sales DESC, booth_menu_id ASC
                LIMIT :limit
              ) s
              """
              + TOP_MENU_JOINS,
      nativeQuery = true)
  List<MenuSalesRow> findTopMenusByQuantity(@Param("limit") int limit);

  @Query(
      value =
          """
          SELECT ROW_NUMBER() OVER (ORDER BY s.sales DESC, s.quantity DESC, s.booth_menu_id ASC) AS menuRank,
          """
              + TOP_MENU_COLUMNS
              + """
              FROM (
                SELECT booth_menu_id, quantity, sales
                FROM menu_sales_summary
                WHERE quantity > 0
                ORDER BY sales DESC, quantity DESC, booth_menu_id ASC
                LIMIT :limit
              ) s
              """
              + TOP_MENU_JOINS,
      nativeQuery = true)
  List<MenuSalesRow> findTopMenusBySales(@Param("limit") int limit);

  /** 전체 부스(주문 없는 부스 포함)에 매출 순위를 매긴 파생 테이블 {@code ranked}. 뒤에 WHERE/ORDER BY를 붙여 쓴다. */
  String RANKED_BOOTH_SALES =
      """
      SELECT ranked.* FROM (
        SELECT ROW_NUMBER() OVER (ORDER BY COALESCE(s.total_sales, 0) DESC, b.id ASC) AS salesRank,
               b.id AS boothId,
               u.name AS universityName,
               d.name AS departmentName,
               COALESCE(s.total_sales, 0) AS totalSales,
               COALESCE(s.order_count, 0) AS orderCount,
               COALESCE(s.total_quantity, 0) AS totalQuantity
        FROM booth b
        JOIN departments d ON d.id = b.department_id
        JOIN universities u ON u.id = d.university_id
        LEFT JOIN booth_sales_summary s ON s.booth_id = b.id
      ) ranked
      """;

  /** 메뉴 TOP 쿼리의 순위 다음 SELECT 컬럼. 상위 N건 파생 테이블 {@code s}를 전제한다. */
  String TOP_MENU_COLUMNS =
      """
             b.id AS boothId,
             bm.id AS boothMenuId,
             u.name AS universityName,
             d.name AS departmentName,
             bm.name_ko AS menuName,
             s.quantity AS quantity,
             s.sales AS sales
      """;

  /** 메뉴 TOP 쿼리의 상위 N건 {@code s} 뒤에 붙는 이름 조인과 정렬. N건에만 PK 조인한다. */
  String TOP_MENU_JOINS =
      """
      JOIN booth_menu bm ON bm.id = s.booth_menu_id
      JOIN booth b ON b.id = bm.booth_id
      JOIN departments d ON d.id = b.department_id
      JOIN universities u ON u.id = d.university_id
      ORDER BY menuRank
      """;
}
