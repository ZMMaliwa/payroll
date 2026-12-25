package za.payroll;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
class PayrollApiTest {
  @Autowired MockMvc web;
  @Autowired JsonMapper json;
  @Autowired JdbcClient db;
  String key, run;

  @BeforeEach void open() throws Exception {
    key = read(send(post("/api/companies"), "preparer", null)).get("key").asString();
    run = get_("/api/runs").get(0).get("id").asString();
  }
  MockHttpServletResponse send(MockHttpServletRequestBuilder r, String person, String body) throws Exception {
    if (key != null) r.header("Authorization", "Bearer " + key);
    r.header("X-Person", person);
    if (body != null) r.contentType(MediaType.APPLICATION_JSON).content(body);
    return web.perform(r).andReturn().getResponse();
  }
  JsonNode read(MockHttpServletResponse r) throws Exception { return json.readTree(r.getContentAsString()); }
  JsonNode get_(String url) throws Exception { return read(send(get(url), "preparer", null)); }
  int step(String step, String person) throws Exception { return send(post("/api/runs/" + run + "/" + step), person, null).getStatus(); }
  JsonNode slip(String name) throws Exception { for (JsonNode s : get_("/api/runs/" + run).get("slips")) if (s.get("name").asString().equals(name)) return s; throw new AssertionError(name); }

  @Test void aRunNeedsTwoPeopleAndIsThenFixed() throws Exception {
    assertEquals(409, step("approve", "approver"));
    long before = slip("Yusuf Patel").get("pay").get("net").asLong();
    assertEquals(200, step("submit", "preparer"));
    assertEquals(403, step("approve", "preparer"));
    assertEquals(409, step("paid", "preparer"));
    assertEquals(409, send(get("/api/runs/" + run + "/bank-file"), "approver", null).getStatus());
    assertEquals(200, step("approve", "approver"));
    assertEquals(200, step("paid", "approver"));
    assertEquals(409, step("send-back", "approver"));
    assertEquals(before, slip("Yusuf Patel").get("pay").get("net").asLong());
    String csv = send(get("/api/runs/" + run + "/bank-file"), "approver", null).getContentAsString();
    assertEquals(8, csv.lines().count());
    assertTrue(csv.contains("\"Sizwe Ndlovu\",MISSING"));
    UUID id = UUID.fromString(run);
    for (String sql : List.of("UPDATE payslip SET net = 1 WHERE run_id = ?", "DELETE FROM payslip WHERE run_id = ?", "UPDATE pay_run SET status = 'DRAFT' WHERE id = ?"))
      assertThrows(org.springframework.dao.DataAccessException.class, () -> db.sql(sql).param(id).update(), sql);
  }

  @Test void theChecksCatchTheUsualMistakes() throws Exception {
    assertEquals(List.of("Below the minimum wage of R30.23 an hour", "No bank account", "First payslip"), slip("Sizwe Ndlovu").get("warnings").valueStream().map(JsonNode::asString).toList());
    assertTrue(slip("Yusuf Patel").get("warnings").get(0).asString().contains("more than last month"));
    assertEquals(0, slip("Lindiwe Khumalo").get("warnings").size());
  }

  @Test void theJournalBalancesAndSarsGetsWhatWasTaken() throws Exception {
    String id = slip("Refilwe Mokoena").get("employeeId").asString();
    for (String x : List.of("{\"employeeId\":\"%s\",\"kind\":\"DEDUCTION\",\"cents\":50000,\"note\":\"Staff loan\"}", "{\"employeeId\":\"%s\",\"kind\":\"UNPAID_LEAVE\",\"quantity\":2}"))
      assertEquals(200, send(post("/api/runs/" + run + "/extras"), "preparer", x.formatted(id)).getStatus());
    JsonNode v = get_("/api/runs/" + run);
    long debit = 0, credit = 0;
    for (JsonNode l : v.get("journal")) { debit += l.get("debit").asLong(); credit += l.get("credit").asLong(); }
    assertTrue(debit > 0);
    assertEquals(debit, credit);
    JsonNode t = v.get("totals");
    assertEquals(t.get("paye").asLong() + t.get("uif").asLong() + t.get("sdl").asLong(), t.get("dueToSars").asLong());
  }

  @Test void aRaiseChangesThisRunButNotHistory() throws Exception {
    JsonNode runs = get_("/api/runs");
    String last = runs.get(1).get("id").asString(), old = get_("/api/runs/" + last).get("slips").toString();
    String id = slip("Refilwe Mokoena").get("employeeId").asString();
    assertEquals(200, send(put("/api/employees/" + id + "/salary"), "preparer", "{\"monthlyCents\":900000}").getStatus());
    assertEquals(900_000, slip("Refilwe Mokoena").get("pay").get("gross").asLong());
    assertEquals(old, get_("/api/runs/" + last).get("slips").toString());
    step("submit", "preparer");
    assertEquals(409, send(put("/api/employees/" + id + "/salary"), "preparer", "{\"monthlyCents\":100}").getStatus());
  }

  @Test void tenClicksAtOnceSubmitOnce() throws Exception {
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Callable<Integer>> clicks = Collections.nCopies(10, () -> step("submit", "preparer"));
      var results = pool.invokeAll(clicks).stream().map(f -> f.resultNow()).collect(Collectors.groupingBy(x -> x, Collectors.counting()));
      assertEquals(Map.of(200, 1L, 409, 9L), results);
    }
    assertTrue(get_("/api/audit").get("intact").asBoolean());
  }

  @Test void aChangedRecordShows() throws Exception {
    assertTrue(get_("/api/audit").get("intact").asBoolean());
    db.sql("UPDATE audit SET what = 'Nothing happened' WHERE n = 3").update();
    assertFalse(get_("/api/audit").get("intact").asBoolean());
  }

  @Test void companiesCantSeeEachOther() throws Exception {
    String theirs = run, mine = key;
    key = null;
    open();
    assertNotEquals(mine, key);
    assertEquals(404, send(get("/api/runs/" + theirs), "preparer", null).getStatus());
    assertEquals(404, send(post("/api/runs/" + theirs + "/submit"), "preparer", null).getStatus());
    key = "wrong";
    assertEquals(401, send(get("/api/runs"), "preparer", null).getStatus());
  }

  @Test void refusesNonsense() throws Exception {
    String id = slip("Johan Botha").get("employeeId").asString();
    for (String x : List.of("{}", "nope", "{\"employeeId\":\"%s\",\"kind\":\"BONUS\",\"cents\":-5}", "{\"employeeId\":\"%s\",\"kind\":\"OVERTIME\",\"quantity\":0}", "{\"employeeId\":\"%s\",\"kind\":\"GIFT\",\"cents\":5}"))
      assertEquals(400, send(post("/api/runs/" + run + "/extras"), "preparer", x.formatted(id)).getStatus(), x);
    assertEquals(200, send(post("/api/runs/" + run + "/extras"), "preparer", "{\"employeeId\":\"%s\",\"kind\":\"DEDUCTION\",\"cents\":90000000}".formatted(id)).getStatus());
    assertEquals(409, step("submit", "preparer")); // he would owe money
  }

  @Test void drawsAPayslipAndAnswersWhatIf() throws Exception {
    byte[] pdf = send(get("/api/runs/" + run + "/payslips/" + slip("Amahle Dlamini").get("employeeId").asString()), "preparer", null).getContentAsByteArray();
    assertEquals("%PDF", new String(pdf, 0, 4));
    java.nio.file.Files.write(java.nio.file.Path.of("target/payslip.pdf"), pdf);
    JsonNode w = read(send(post("/api/what-if"), "preparer", "{\"cents\":2500000,\"fromNet\":true,\"age\":35,\"retirementPercent\":0,\"medicalMembers\":0}"));
    assertEquals(2_500_000, w.get("pay").get("net").asLong(), 1);
  }
}
