/* 
 * Copyright (c) SKU LIKELION 
 */
package com.skulikelion.festival.domain.statistics.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;

import com.skulikelion.festival.domain.booth.entity.Booth;
import com.skulikelion.festival.domain.booth.entity.BoothMenu;
import com.skulikelion.festival.domain.booth.enums.MenuCategory;
import com.skulikelion.festival.domain.booth.enums.TimeType;
import com.skulikelion.festival.domain.booth.repository.BoothMenuRepository;
import com.skulikelion.festival.domain.booth.repository.BoothRepository;
import com.skulikelion.festival.domain.support.IntegrationTestSupport;
import com.skulikelion.festival.domain.university.entity.Department;
import com.skulikelion.festival.domain.university.entity.University;
import com.skulikelion.festival.domain.university.enums.Region;
import com.skulikelion.festival.domain.university.repository.DepartmentRepository;
import com.skulikelion.festival.domain.university.repository.UniversityRepository;

/**
 * 매출 사전 집계 증감 SQL을 실제 MySQL 위에서 검증합니다. (LLD-0008 13.2 I1, I2)
 *
 * <p>테스트마다 트랜잭션을 롤백하므로 다른 테스트와 집계 행을 공유하지 않는다. ⚠️ Docker Desktop이 실행 중이어야 한다.
 */
@Transactional
@DisplayName("매출 집계 Repository는")
class SalesSummaryRepositoryIntegrationTest extends IntegrationTestSupport {

  @Autowired private SalesSummaryRepository salesSummaryRepository;
  @Autowired private UniversityRepository universityRepository;
  @Autowired private DepartmentRepository departmentRepository;
  @Autowired private BoothRepository boothRepository;
  @Autowired private BoothMenuRepository boothMenuRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  private record Item(BoothMenu menu, int quantity) {}

  private Booth saveBooth(String universityName, String departmentName) {
    University university =
        universityRepository.saveAndFlush(
            University.builder().name(universityName).region(Region.JEJU).build());
    Department department =
        departmentRepository.saveAndFlush(
            Department.builder().university(university).name(departmentName).build());
    return boothRepository.saveAndFlush(Booth.builder().department(department).build());
  }

  private BoothMenu saveMenu(Booth booth, String name, int price) {
    return boothMenuRepository.saveAndFlush(
        BoothMenu.builder()
            .booth(booth)
            .nameKo(name)
            .price(price)
            .timeType(TimeType.ALL)
            .category(MenuCategory.MAIN)
            .build());
  }

  /** 상태와 무관하게 주문·항목만 넣는다. 집계 반영은 테스트가 직접 호출한다. */
  private long saveOrder(Item... items) {
    int total = 0;
    for (Item item : items) {
      total += item.menu().getPrice() * item.quantity();
    }
    int totalOrderPrice = total;
    KeyHolder keyHolder = new GeneratedKeyHolder();
    jdbcTemplate.update(
        con -> {
          PreparedStatement ps =
              con.prepareStatement(
                  "INSERT INTO orders (customer_name, customer_phone_number, total_order_price,"
                      + " order_status, created_at, modified_at)"
                      + " VALUES ('테스트', '010-0000-0000', ?, 'COOKING', NOW(6), NOW(6))",
                  Statement.RETURN_GENERATED_KEYS);
          ps.setInt(1, totalOrderPrice);
          return ps;
        },
        keyHolder);
    long orderId = Objects.requireNonNull(keyHolder.getKey()).longValue();
    for (Item item : items) {
      jdbcTemplate.update(
          "INSERT INTO order_items (quantity, menu_price, total_order_item_price, order_id,"
              + " booth_menu_id) VALUES (?, ?, ?, ?, ?)",
          item.quantity(),
          item.menu().getPrice(),
          item.menu().getPrice() * item.quantity(),
          orderId,
          item.menu().getId());
    }
    return orderId;
  }

  private Map<String, Object> boothSummary(Booth booth) {
    List<Map<String, Object>> rows =
        jdbcTemplate.queryForList(
            "SELECT total_sales, order_count, total_quantity FROM booth_sales_summary"
                + " WHERE booth_id = ?",
            booth.getId());
    return rows.isEmpty() ? null : rows.getFirst();
  }

  private Map<String, Object> menuSummary(BoothMenu menu) {
    List<Map<String, Object>> rows =
        jdbcTemplate.queryForList(
            "SELECT quantity, sales FROM menu_sales_summary WHERE booth_menu_id = ?", menu.getId());
    return rows.isEmpty() ? null : rows.getFirst();
  }

  private long longOf(Map<String, Object> row, String column) {
    return ((Number) row.get(column)).longValue();
  }

  @Test
  @DisplayName("주문 하나를 +1 반영하면 부스별·메뉴별 합계가 주문 항목 합계와 같다")
  void appliesOrderItemsPerBoothAndMenu() {
    Booth boothA = saveBooth("집계증가대학교", "가학과");
    Booth boothB = saveBooth("집계증가대학교2", "나학과");
    BoothMenu a1 = saveMenu(boothA, "가메뉴1", 3000);
    BoothMenu a2 = saveMenu(boothA, "가메뉴2", 5000);
    BoothMenu b1 = saveMenu(boothB, "나메뉴1", 7000);
    long orderId = saveOrder(new Item(a1, 2), new Item(a2, 1), new Item(b1, 3));

    salesSummaryRepository.applyBoothSales(orderId, 1);
    salesSummaryRepository.applyMenuSales(orderId, 1);

    Map<String, Object> a = boothSummary(boothA);
    assertThat(a).isNotNull();
    assertThat(longOf(a, "total_sales")).isEqualTo(11000L);
    assertThat(longOf(a, "order_count")).isEqualTo(1L);
    assertThat(longOf(a, "total_quantity")).isEqualTo(3L);

    Map<String, Object> b = boothSummary(boothB);
    assertThat(b).isNotNull();
    assertThat(longOf(b, "total_sales")).isEqualTo(21000L);
    assertThat(longOf(b, "order_count")).isEqualTo(1L);
    assertThat(longOf(b, "total_quantity")).isEqualTo(3L);

    Map<String, Object> menuA1 = menuSummary(a1);
    assertThat(menuA1).isNotNull();
    assertThat(longOf(menuA1, "quantity")).isEqualTo(2L);
    assertThat(longOf(menuA1, "sales")).isEqualTo(6000L);
    assertThat(longOf(menuSummary(b1), "sales")).isEqualTo(21000L);
  }

  @Test
  @DisplayName("여러 주문은 누적되고, -1 반영하면 그 주문 몫만 빠지며 행은 0으로 남는다")
  void accumulatesAndSubtracts() {
    Booth booth = saveBooth("집계누적대학교", "다학과");
    BoothMenu menu = saveMenu(booth, "다메뉴", 4000);
    long first = saveOrder(new Item(menu, 1));
    long second = saveOrder(new Item(menu, 2));

    salesSummaryRepository.applyBoothSales(first, 1);
    salesSummaryRepository.applyMenuSales(first, 1);
    salesSummaryRepository.applyBoothSales(second, 1);
    salesSummaryRepository.applyMenuSales(second, 1);

    Map<String, Object> accumulated = boothSummary(booth);
    assertThat(accumulated).isNotNull();
    assertThat(longOf(accumulated, "total_sales")).isEqualTo(12000L);
    assertThat(longOf(accumulated, "order_count")).isEqualTo(2L);
    assertThat(longOf(menuSummary(menu), "quantity")).isEqualTo(3L);

    salesSummaryRepository.applyBoothSales(second, -1);
    salesSummaryRepository.applyMenuSales(second, -1);

    Map<String, Object> afterRevert = boothSummary(booth);
    assertThat(longOf(afterRevert, "total_sales")).isEqualTo(4000L);
    assertThat(longOf(afterRevert, "order_count")).isEqualTo(1L);
    assertThat(longOf(afterRevert, "total_quantity")).isEqualTo(1L);
    assertThat(longOf(menuSummary(menu), "sales")).isEqualTo(4000L);

    salesSummaryRepository.applyBoothSales(first, -1);
    salesSummaryRepository.applyMenuSales(first, -1);

    Map<String, Object> zero = boothSummary(booth);
    assertThat(zero).isNotNull();
    assertThat(longOf(zero, "order_count")).isZero();
    assertThat(longOf(menuSummary(menu), "quantity")).isZero();
  }

  private Map<String, Object> hourlySummary(LocalDateTime salesHour) {
    List<Map<String, Object>> rows =
        jdbcTemplate.queryForList(
            "SELECT total_sales, order_count FROM hourly_sales_summary WHERE sales_hour = ?",
            salesHour);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  @Test
  @DisplayName("시 버킷은 같은 시끼리 누적되고, -1 반영하면 빠지며, 다른 시는 다른 행이 된다")
  void appliesHourlySalesPerBucket() {
    LocalDateTime nineteen = LocalDateTime.of(1999, 5, 13, 19, 0);
    LocalDateTime twenty = LocalDateTime.of(1999, 5, 13, 20, 0);

    salesSummaryRepository.applyHourlySales(nineteen, 12000L, 1);
    salesSummaryRepository.applyHourlySales(nineteen, 8000L, 1);
    salesSummaryRepository.applyHourlySales(twenty, 5000L, 1);

    Map<String, Object> at19 = hourlySummary(nineteen);
    assertThat(at19).isNotNull();
    assertThat(longOf(at19, "total_sales")).isEqualTo(20000L);
    assertThat(longOf(at19, "order_count")).isEqualTo(2L);
    assertThat(longOf(hourlySummary(twenty), "total_sales")).isEqualTo(5000L);

    salesSummaryRepository.applyHourlySales(nineteen, 8000L, -1);

    Map<String, Object> reverted = hourlySummary(nineteen);
    assertThat(longOf(reverted, "total_sales")).isEqualTo(12000L);
    assertThat(longOf(reverted, "order_count")).isEqualTo(1L);
  }
}
