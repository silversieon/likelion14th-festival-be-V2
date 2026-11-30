/* 
 * Copyright (c) SKU LIKELION 
 */
package com.skulikelion.festival.domain.order.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;

import com.skulikelion.festival.domain.booth.entity.Booth;
import com.skulikelion.festival.domain.booth.repository.BoothRepository;
import com.skulikelion.festival.domain.order.dto.response.CanceledOrderResponse;
import com.skulikelion.festival.domain.order.dto.response.CompletedOrderResponse;
import com.skulikelion.festival.domain.order.dto.response.CookingOrderResponse;
import com.skulikelion.festival.domain.order.dto.response.WaitingOrderResponse;
import com.skulikelion.festival.domain.support.IntegrationTestSupport;
import com.skulikelion.festival.domain.university.entity.Department;
import com.skulikelion.festival.domain.university.entity.University;
import com.skulikelion.festival.domain.university.enums.Region;
import com.skulikelion.festival.domain.university.repository.DepartmentRepository;
import com.skulikelion.festival.domain.university.repository.UniversityRepository;

/**
 * 부스 주문 조회가 {@code orders.booth_id}를 쓰는지 실제 MySQL에서 검증합니다. (LLD-0010 13.2)
 *
 * <p>주문 항목 없이 {@code booth_id}만 가진 주문을 넣는다. 3단계 조인을 쓰는 옛 쿼리로는 이 주문이 하나도 나오지 않으므로, 조회가 반정규화 컬럼을 읽는다는
 * 것을 고정한다. ⚠️ Docker Desktop이 실행 중이어야 한다.
 */
@Transactional
@DisplayName("OrderRepository 부스 주문 조회는")
class OrderRepositoryIntegrationTest extends IntegrationTestSupport {

  private static final LocalDateTime BASE = LocalDateTime.of(1997, 7, 7, 18, 0);

  @Autowired private OrderRepository orderRepository;
  @Autowired private UniversityRepository universityRepository;
  @Autowired private DepartmentRepository departmentRepository;
  @Autowired private BoothRepository boothRepository;
  @Autowired private JdbcTemplate jdbcTemplate;

  private Long boothId;
  private Long otherBoothId;

  @BeforeEach
  void setUp() {
    University university =
        universityRepository.saveAndFlush(
            University.builder().name("반정규화대학교").region(Region.JEJU).build());
    boothId = saveBooth(university, "반정규화학과").getId();
    otherBoothId = saveBooth(university, "다른부스학과").getId();
  }

  private Booth saveBooth(University university, String name) {
    Department department =
        departmentRepository.saveAndFlush(
            Department.builder().university(university).name(name).build());
    return boothRepository.saveAndFlush(Booth.builder().department(department).build());
  }

  /** 항목 없이 주문만 넣는다. 시각 인자는 null이면 비운다. */
  private long saveOrder(
      Long booth,
      String status,
      String customerName,
      int total,
      LocalDateTime createdAt,
      LocalDateTime modifiedAt,
      LocalDateTime completedAt,
      LocalDateTime canceledAt) {
    KeyHolder keyHolder = new GeneratedKeyHolder();
    jdbcTemplate.update(
        con -> {
          PreparedStatement ps =
              con.prepareStatement(
                  "INSERT INTO orders (booth_id, customer_name, customer_phone_number,"
                      + " total_order_price, order_status, created_at, modified_at, completed_at,"
                      + " canceled_at, order_cancel_reason)"
                      + " VALUES (?, ?, '010-0000-0000', ?, ?, ?, ?, ?, ?, ?)",
                  Statement.RETURN_GENERATED_KEYS);
          ps.setLong(1, booth);
          ps.setString(2, customerName);
          ps.setInt(3, total);
          ps.setString(4, status);
          ps.setTimestamp(5, Timestamp.valueOf(createdAt));
          ps.setTimestamp(6, Timestamp.valueOf(modifiedAt == null ? createdAt : modifiedAt));
          ps.setTimestamp(7, completedAt == null ? null : Timestamp.valueOf(completedAt));
          ps.setTimestamp(8, canceledAt == null ? null : Timestamp.valueOf(canceledAt));
          ps.setString(9, canceledAt == null ? null : "CUSTOMER_REQUEST");
          return ps;
        },
        keyHolder);
    return Objects.requireNonNull(keyHolder.getKey()).longValue();
  }

  private long waiting(Long booth, LocalDateTime createdAt) {
    return saveOrder(booth, "WAITING", "대기", 1000, createdAt, null, null, null);
  }

  @Test
  @DisplayName("대기 목록은 그 부스의 WAITING 주문만 생성 시각 오름차순으로 주고, 커서 다음부터 이어 준다")
  void waitingOrdersUseBoothIdAndCursor() {
    long first = waiting(boothId, BASE);
    long second = waiting(boothId, BASE.plusMinutes(1));
    long third = waiting(boothId, BASE.plusMinutes(2));
    waiting(otherBoothId, BASE);
    saveOrder(boothId, "COOKING", "조리", 1000, BASE, null, null, null);

    List<WaitingOrderResponse> page1 =
        orderRepository.findWaitingOrdersByBoothId(boothId, null, null, 3);
    assertThat(page1)
        .extracting(WaitingOrderResponse::getOrderId)
        .containsExactly(first, second, third);

    List<WaitingOrderResponse> page2 =
        orderRepository.findWaitingOrdersByBoothId(boothId, BASE, first, 3);
    assertThat(page2).extracting(WaitingOrderResponse::getOrderId).containsExactly(second, third);
  }

  @Test
  @DisplayName("같은 생성 시각의 주문은 id 순으로 정렬되어 페이지 경계에서 누락·중복 없이 이어진다")
  void sameTimestampOrdersAreTieBrokenById() {
    long a = waiting(boothId, BASE);
    long b = waiting(boothId, BASE);
    long c = waiting(boothId, BASE);

    List<WaitingOrderResponse> page1 =
        orderRepository.findWaitingOrdersByBoothId(boothId, null, null, 2);
    assertThat(page1).extracting(WaitingOrderResponse::getOrderId).containsExactly(a, b);

    List<WaitingOrderResponse> page2 =
        orderRepository.findWaitingOrdersByBoothId(boothId, BASE, b, 2);
    assertThat(page2).extracting(WaitingOrderResponse::getOrderId).containsExactly(c);
  }

  @Test
  @DisplayName("조리 목록은 그 부스의 COOKING 주문만 수정 시각 오름차순으로 준다")
  void cookingOrdersUseBoothId() {
    long late = saveOrder(boothId, "COOKING", "조리", 1000, BASE, BASE.plusMinutes(9), null, null);
    long early = saveOrder(boothId, "COOKING", "조리", 1000, BASE, BASE.plusMinutes(3), null, null);
    saveOrder(otherBoothId, "COOKING", "조리", 1000, BASE, BASE.plusMinutes(1), null, null);

    List<CookingOrderResponse> result =
        orderRepository.findCookingOrdersByBoothId(boothId, null, null, 10);

    assertThat(result).extracting(CookingOrderResponse::getOrderId).containsExactly(early, late);
  }

  @Test
  @DisplayName("완료 목록은 그 부스의 COMPLETED 주문만 완료 시각 내림차순으로 주고 날짜·키워드 조건을 지킨다")
  void completedOrdersUseBoothIdWithFilters() {
    long older =
        saveOrder(boothId, "COMPLETED", "김철수", 1000, BASE, null, BASE.plusMinutes(10), null);
    long newer =
        saveOrder(boothId, "COMPLETED", "김영희", 1000, BASE, null, BASE.plusMinutes(20), null);
    saveOrder(boothId, "COMPLETED", "이민수", 1000, BASE, null, BASE.plusMinutes(30), null);
    saveOrder(boothId, "COMPLETED", "김다른날", 1000, BASE.plusDays(1), null, BASE.plusDays(1), null);
    saveOrder(otherBoothId, "COMPLETED", "김부스", 1000, BASE, null, BASE.plusMinutes(40), null);

    List<CompletedOrderResponse> result =
        orderRepository.findCompletedOrdersByBoothIdAndDateAndKeyword(
            boothId, LocalDate.of(1997, 7, 7), "김", null, null, 10);

    assertThat(result).extracting(CompletedOrderResponse::getOrderId).containsExactly(newer, older);
  }

  @Test
  @DisplayName("취소 목록은 그 부스의 CANCELED 주문만 취소 시각 내림차순으로 준다")
  void canceledOrdersUseBoothId() {
    long older = saveOrder(boothId, "CANCELED", "취소", 1000, BASE, null, null, BASE.plusMinutes(5));
    long newer = saveOrder(boothId, "CANCELED", "취소", 1000, BASE, null, null, BASE.plusMinutes(15));
    saveOrder(otherBoothId, "CANCELED", "취소", 1000, BASE, null, null, BASE.plusMinutes(25));

    List<CanceledOrderResponse> result =
        orderRepository.findCanceledOrdersByBoothIdAndDateAndKeyword(
            boothId, null, null, null, null, 10);

    assertThat(result).extracting(CanceledOrderResponse::getOrderId).containsExactly(newer, older);
  }

  @Test
  @DisplayName("부스 매출은 그 부스의 COMPLETED 금액만 더하고 기간 조건을 지킨다")
  void salesUseBoothId() {
    saveOrder(boothId, "COMPLETED", "완료", 3000, BASE, null, BASE.plusMinutes(1), null);
    saveOrder(boothId, "COMPLETED", "완료", 5000, BASE, null, BASE.plusDays(2), null);
    saveOrder(boothId, "CANCELED", "취소", 7000, BASE, null, null, BASE.plusMinutes(2));
    saveOrder(otherBoothId, "COMPLETED", "다른", 9000, BASE, null, BASE.plusMinutes(1), null);

    LocalDateTime dayStart = BASE.toLocalDate().atStartOfDay();
    assertThat(orderRepository.findTotalSalesByBoothId(boothId)).isEqualTo(8000L);
    assertThat(
            orderRepository.findTotalSalesByBoothIdAndDateBetween(
                boothId, dayStart, dayStart.plusDays(1)))
        .isEqualTo(3000L);
    assertThat(orderRepository.findCompletedOrderTotalAmountByBoothId(boothId).getSales())
        .isEqualTo(8000L);
    assertThat(
            orderRepository
                .findCompletedOrderTotalAmountByBoothIdAndDate(
                    boothId, dayStart, dayStart.plusDays(1))
                .getSales())
        .isEqualTo(3000L);
  }
}
