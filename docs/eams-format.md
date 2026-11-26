# 金智 EAMS 课表数据格式调研报告

> 目标：为安徽科技学院（AHSTU，`jwxt.ahstu.edu.cn/eams/`）课表 App 的解析器提供**离线、可信**的格式依据。
>
> 调研方式：只读 GitHub 开源代码与公开技术博客，**全程未访问 `ahstu.edu.cn` 任何地址**。
>
> 生成日期：2026-11-25

---

## 0. 证据等级约定

报告里每条结论都标注来源等级，请按等级决定信任度：

| 标记 | 含义 |
|---|---|
| **【源码·AHSTU】** | 直接来自适配**本校** `jwxt.ahstu.edu.cn` 的开源代码。最可信。 |
| **【源码·EAMS】** | 来自 EAMS 平台自身的 JavaScript（构造函数、注释），跨校通用。 |
| **【源码·他校】** | 来自其他使用 EAMS 的学校（上科大 / 电子科大）的解析代码。结构可信，具体取值可能随校配置不同。 |
| **【博客】** | 来自第三方技术博客的抓包笔记。参考价值高但可能过时。 |
| **【推断】** | 由上述证据推导，**没有直接源码佐证**。使用前必须用真实样本验证。 |
| **【未确认】** | 没找到任何依据。 |

---

## 1. 最重要的结论先说（TL;DR）

1. **本校已在开源代码中被完整适配过**，仓库是 [XFY9326/Schedule](https://github.com/XFY9326/Schedule)（PureSchedule），含 `AHSTUCourseProvider.kt` + `AHSTUCourseParser.kt`。这是本次最有价值的发现，第 2、3 节大量引用它。
2. 课表页里那个 JS 变量**不叫 `lessonTable`**，在 EAMS 官方脚本里叫 **`table0`**，是 `new CourseTable(year, unitCounts, type)`。`lessonTable` / `semesterLessonTable` 这几个名字 **【未确认】**，在查到的所有源码里都没出现过。
3. **`unitCount` 是"一天有多少个节次单元格"，不是"大节数"**。本校 `unitCount = 12`（12 个小节，2 小节一大节 = 6 大节）。
4. `TaskActivity` 参数顺序来自 EAMS 平台自身源码：`(teacherId, teacherName, courseId, courseName, roomId, roomName, vaildWeeks, taskId, ...)`。**"教师姓名"是第 2 个参数、"课程名"是第 4 个参数**（不是常说的第 3、4 个）。不同学校"教师在前/课程在前"的差异源于**平台版本**，见 §2.3、§2.4。
5. 周次串（`vaildWeeks`）是 **0/1 字符串**，**下标 0 是填充位**，下标 1 = 第 1 周。

---

## 2. 课表页 HTML 的真实 JS 结构

### 2.1 页面级变量

**获取到的课表响应体不是纯 JSON，也不是纯 HTML，而是"HTML + 内嵌 `<script>`"**：整段课表数据以 JS 语句形式写在一个 `<script>` 里。

【源码·AHSTU】`AHSTUCourseProvider.onLoadCoursesHtml()` 的做法非常能说明问题——它把响应当 HTML 解析，**只取 `div#ExportA > script` 的 innerHTML** 交给解析器：

```kotlin
// XFY9326/Schedule — AHSTUCourseProvider.kt:136-149
val courseHtml: String = Jsoup.connect("$JWXT_URL/eams/courseTableForStd!courseTable.action")
    .method(Connection.Method.GET)
    .cookies(cookieMap)
    .data("setting.kind", "std")
    .data("semester.id", semesterId)
    .data("ids", ids)
    .execute()
    .body()

// 从html中解析js
val html = Jsoup.parse(courseHtml)
val js = html.selectSingle("div#ExportA > script")

return js.html()
```

> **对本项目的直接价值**：解析目标应限定为 **`div#ExportA > script`** 的内容，而不是整个页面。这是本校适配者验证过的选择器。
> 备选（他校源码常用）：取 `document.getElementsByTagName('script')` 的最后一个或倒数第二个。

### 2.2 变量的真实名字与构造函数

EAMS 平台自带脚本里，课表对象由 `CourseTable` 构造函数创建。这是**平台源码原文**（从本校上科大的 `HackHeader.js` 中留存，该文件是把 EAMS 原版 JS 直接内联出来的产物）：

【源码·EAMS】`CourseTable(year, unitCounts, type)`：

```javascript
/***************************************************************************
 * course table dispaly occupy of teacher,room and andminClass. It also
 * represent data model of any course arrangement. For example student's
 * course table,single course's table,teacher's course table,and
 * adminClass's course table,even major's .
 **************************************************************************/
function CourseTable(year, unitCounts, type) {
  this.unitCounts = unitCounts;
  this.activities = [unitCounts];
  this.type = type;
  this.year = year;
  var date = new Date();
  // 日期中的月份为该月份的数字减一
  date.setFullYear(year, 11, 31);
  this.endAtSat = false;
  if (6 == date.getDay()) {
    this.endAtSat = true;
  }

  this.marshalContents = new Array(unitCounts);
  for (var k = 0; k < unitCounts; k++) {
    this.activities[k] = [];
  }

  this.mergeAll = mergeAll;
  this.marshal = marshalByTeacherCourse;
  // return true,if this.activities[first] and this.activities[second] has
  // same vaildWeeks and roomId pair set.
  this.isSame = isSameActivities;
  this.isTimeConflictWith = isTimeConflictWith;
  this.marshalTable = marshalTable;
  this.marshalTableForAdminclass = marshalTableForAdminclass;
  this.fill = fillTable;
  this.marshalForAdminclass = marshalForAdminclass;
}
```

于是页面上的实例通常写作：

```javascript
var table0 = new CourseTable(2024, 12, "std");
// 然后对每个时间格 push 活动：
table0.activities[31] = [activity1, activity2];
```

**关于 `year`**：`year` 是**公历年份（如 2024）**，而且构造函数会 `date.setFullYear(year, 11, 31)` 后用 `date.getDay()` 判断 **12 月 31 日是不是周六**，据此设置 `endAtSat`（用于决定 `vaildWeeks` 是否需要左移一位）。这不是"学期起始年"或"第几学年"。

> ⚠️ **`lessonTable` / `semesterLessonTable` / `startWeek` / `maxWeek` 作为页面全局变量名：全部【未确认】**。
> 在本次查到的**全部**源码（本校适配器、上科大两套、电子科大、EAMS 平台脚本、ICS 导出器）中，出现的是：
> - `table0` / `table0.activities` / `table0.unitCounts`（【源码·他校 + 源码·EAMS】）
> - `unitCount`（在 `index = N*unitCount+M` 这类赋值语句里）（【源码·他校】）
> - `vaildWeeks`（注意是 `vaild` 这个**拼写错误**，EAMS 平台原文如此）
>
> `startWeek` 只作为 **HTTP 参数**出现（`startWeek=1`），不作为页面变量。
> `semesterLessonTable` / `maxWeek` 两个词在 GitHub 搜索中**没有命中任何 EAMS 课表代码**。

### 2.3 `new TaskActivity(...)` 的完整参数表

这是 EAMS 平台脚本里的**函数定义原文**：

【源码·EAMS】

```javascript
// new taskAcitvity
function TaskActivity(
  teacherId,
  teacherName,
  courseId,
  courseName,
  roomId,
  roomName,
  vaildWeeks,
  taskId,
  remark,
  assistantName,
  experiItemName
) {
  this.teacherId = teacherId;
  this.teacherName = teacherName;
  this.courseId = courseId;
  this.courseName = courseName;
  this.roomId = roomId;
  this.roomName = roomName;
  this.vaildWeeks = vaildWeeks; // 53个0/1组成的字符串，代表了一年的53周
  this.taskId = taskId;
  this.marshal = marshalValidWeeks;
  this.addAbbreviate = addAbbreviate;
  this.clone = cloneTaskActivity;
  this.canMergeWith = canMergeWith;
  this.isSame = isSameActivity;
  this.toString = activityInfo;
  this.adjustClone = adjustClone;
  this.leftShift = leftShift;
  this.needLeftShift = needLeftShift;
  this.remark = remark;
  this.assistantName = assistantName;
  this.experiItemName = experiItemName;
}
```

| # | 形参 | 含义 | 类型 | 取值示例 | 证据 |
|---|---|---|---|---|---|
| 0 | `teacherId` | 教师 ID | 字符串数字 | `"2005078"` | 【源码·EAMS】 |
| 1 | `teacherName` | **教师姓名** | 字符串 | `"王小明"` | 【源码·EAMS】 |
| 2 | `courseId` | 课程 ID / 教学班 ID | 字符串数字 | `"1234"` | 【源码·EAMS】 |
| 3 | `courseName` | **课程名**（常带括号后缀） | 字符串 | `"高等数学(1)"` / `"大学物理实验"` | 【源码·EAMS】 |
| 4 | `roomId` | 教室 ID | 字符串数字 | `"88"` | 【源码·EAMS】 |
| 5 | `roomName` | 教室名 | 字符串 | `"教1-201"` | 【源码·EAMS】 |
| 6 | `vaildWeeks` | **周次 0/1 串** | 字符串 | `"011111111111111100000..."` | 【源码·EAMS】 |
| 7 | `taskId` | 任务 ID | 字符串数字 | `"5678"` | 【源码·EAMS】 |
| 8 | `remark` | 备注 | 字符串 | `""` | 【源码·EAMS】 |
| 9 | `assistantName` | 助教 | 字符串 | `""` | 【源码·EAMS】 |
| 10 | `experiItemName` | 实验项目名 | 字符串 | `""` | 【源码·EAMS】 |

> **关于"第 3、第 4 个参数到底是教师还是课程名"这个疑问——正确答案是：它俩从来不是"第 3、第 4 个"**，而是 **`teacherName`（数组下标 1）** 和 **`courseName`（数组下标 3）**。
> 之所以网上流传"第 3 个是教师 / 第 3 个是课程"两种互相矛盾的说法，是因为大家数法不同，且**部分学校**的 `TaskActivity` 前面少了 `teacherId`/`courseId`。见下节两校对照。

### 2.4 两所学校的真实对照（回答"教师/课程怎么区分"）

#### 样例 A —— 电子科技大学 UESTC，**索引 3 = 教师、索引 7 = 课程名**

【源码·他校】`Yidadaa/UESTC_Helper`，`src/components/course/parser.js`：

```javascript
func.parseCourseData = (sourceText) => {
  const pHtml = JSON.stringify(sourceText).match(/activity = new TaskActivity.*activity/g);
  if (!pHtml) return [];
  let tmp = pHtml && pHtml[0].split('activity =');
  let data = [];
  tmp.forEach(function (value) {
    if (value.length) {
      // 取括号内全部参数，去掉逗号，按 '\\"' 切分
      let info = value.match(/TaskActivity\((.*)\)/)[1].replace(/\,/g, '').split('\\"');
      let tmpTime = value.match(/index =.*?\;/g);
      let time = [];
      tmpTime.forEach(function (v) { time.push(v.match(/\d+/g)); });
      data.push({ info: info, time: time });
    }
  });
  data = data.map(function (v) {
    return {
      courseName: v.info[7].split('(')[0],                    // ← 课程名（去掉括号后缀）
      courseId:   v.info[7].split('(')[1].replace(')', ''),  // ← 课程 ID（从括号里取！）
      teacher:    v.info[3],                                  // ← 教师姓名
      room:       v.info[11],                                 // ← 教室
      time:       v.time,
      date:       func.timeStringParser(v.info[13])           // ← 周次串
    };
  });
  return data;
}
```

因为源串先按 `"` 切分过，`info` 数组里混进了空串/数字，所以奇数位是"字符串值"：`info[3]`=教师、`info[7]`=课程名、`info[11]`=教室、`info[13]`=周次串。换算回真实实参位置就是 **`teacherName`=第2个(0-based 1)**、**`courseName`=第4个(0-based 3)**、**`roomName`=第6个(0-based 5)**、**`vaildWeeks`=第7个(0-based 6)**。**与 §2.3 的平台定义完全一致。**

> 注意 UESTC 这里把 `v.info[7]` 用 `split('(')` 拆成"课程名(课程ID)"——说明**本校课程名常带括号后缀**，不要直接拿整个字符串当课程名。

#### 样例 B —— 上海科技大学 ShanghaiTech，**正则位置确认：课程名在教室前，教师另有来源**

【源码·他校】`GregTaoo/CoursePrettier`，`IDS/Eams.py:95`，用一条正则一次性抓 4 个字段：

```python
# 匹配: ...),"<课程名>","<教室>","<周次串>",
match0 = re.findall(r'\),"[0-9A-Za-z().]+","(.*?\([0-9A-Za-z().]+\))","[\d,-]+","(.*?)","([01]+)",', course_str)
```

解读这个正则的四个捕获/锚点：

| 正则片段 | 含义 |
|---|---|
| `\),"[0-9A-Za-z().]+",` | 前一参（课程 ID 或 ID 串）以 `),` 结束 |
| `"(.*?\([0-9A-Za-z().]+\))"` | **课程名**，且**必须带一对括号**（如 `高等数学(1)`） |
| `"[\d,-]+"` | 一个 `数字/逗号/短横线` 构成的字段（教学班或课程代码） |
| `"(.*?)"` | **教室名** |
| `"([01]+)"` | **周次 0/1 串** |

**关键点：这家学校的 `courseName` 也带括号**，正则强行要求 `\(...\)`。这说明"课程名带括号后缀"是 EAMS 的普遍现象（通常是课程类别或教学班标识）。

同时，**教师名并不在 `TaskActivity` 参数里取**，而是单独从紧邻的 `var actTeachers = [{id:...,name:"..."}, ...];` 中提取：

```python
match2 = re.search(r'var actTeachers = \[(.*?)];', course_str, re.DOTALL)
teachers = ''
if match2:
    names = re.findall(r'name:"([^"]+)"', match2.group(1))
    teachers = ','.join(names)
```

本校适配器同样是这个套路：

【源码·AHSTU】`AHSTUCourseParser.kt:15,106-107` —— 教师用独立正则 `\[\{id:\d+,name:"(.*?)",lab:(false|true)\}\];`，课程名用 `actTeacherName.join(','),"..."` 那条正则。

**结论：**
- **通用可靠路径**：教师名从 `var teachers = [...]` / `var actTeachers = [...]` 里按 `name:"..."` 提取；课程名/教室/周次从 `TaskActivity(...)` 参数按位置取。
- **不同学校"教师 vs 课程"看起来顺序相反，实为不同版本**：较老/较简版本 `TaskActivity` 只有 `(teacherName, courseName, ...)` 少数参数（教师在前）；完整版多了前置的 `teacherId`/`courseId`，且把教师名改由 `teachers` 数组提供。**两者不能靠"数第几位"一刀切，必须锚定 `teacherName`/`courseName` 语义或走 `teachers` 数组。**

### 2.5 `tasks[].index` 的含义（节次下标，0 起）

页面上每个"时间格"用 `index = 星期几 * unitCount + 第几节` 定位。EAMS 用**带乘法的赋值**写：

【源码·AHSTU】`AHSTUCourseParser.kt:20` 的正则就是针对这个语法：

```kotlin
private val patternDay = "(\\d+)\\*[\\s]*unitCount[\\s]*\\+(\\d+)".toRegex()
...
val matcherTime = patternDay.findAll(item)
for (timeMatchResult in matcherTime.iterator()) {
    val w = timeMatchResult.groupValues[1].toInt() + 1        // 星期几：0-based → 1-based
    if (tp.containsKey(w)) {
        tp[w]!![1] = tp[w]!![1] + 1                            // 同一天再次出现 → 连堂数 +1
    } else {
        tp[w] = intArrayOf(timeMatchResult.groupValues[2].toInt() + 1, 1)  // 第几节：0-based → 1-based
    }
}
```

【源码·他校】`GregTaoo/CoursePrettier` 的等价写法（两种语法都认）：

```python
match1 = re.findall(r'index =(\d+)\*unitCount\+(\d+);', course_str)
for value in match1:
    weekday = int(value[0]) + 1   # 0-based → 1-based
    clazz   = int(value[1]) + 1   # 0-based → 1-based
```

**所以：**

| 表达式 | 含义 | 是否 0 起 |
|---|---|---|
| `Math.floor(index / unitCount)` | **星期几**（0 = 周一） | **0 起** |
| `index % unitCount` | **当天第几节**（0 = 第 1 节） | **0 起** |
| `index = 星期 * unitCount + 节` | 上面两者的编码 | — |

**关于 `parseInt(act.activities[j].index/2)` 这种写法**：
- `activities[j].index` 在某些版本里**确实是"节次下标"的字段名**，但本次查到的**所有源码里 `index` 都是页面上的 JS 变量/表达式名（`index = 1*unitCount+0;`），不是对象的 `.index` 属性**。**【未确认】**是否存在 `act.index` 这个对象字段。
- `/2` 是在**把"小节"折算成"大节"**（2 小节 = 1 大节）。这对于 `unitCount = 12`（12 小节 = 6 大节）成立；**如果本校 `unitCount` 本身就已经是"大节"口径，就不要再除 2**。这一点必须用真实样本核对（见 §3）。

**一节课占几个节次**：一节课会在页面 JS 里产生 **多条 `index = ...` 赋值**，每多一节就多一条。本校适配器正是用"同一天再次出现则连堂数 +1"来还原连堂（见上面 `AHSTUCourseParser` 代码）。所以**节数 = 同一 `taskId` 的 `index` 条数**，典型 2 条（一大节）。

### 2.6 `tasks[].startWeek / fromWeek / endWeek / step` —— 这些字段**都不存在**

| 字段 | 状态 |
|---|---|
| `startWeek` | **页面不存在**。只作为 **HTTP 请求参数**（`startWeek=1`）出现【源码·他校】。另有 `marshal(weekOccupy, from, startWeek, endWeek)` 这样的**函数形参**【源码·EAMS】，不是数据字段。 |
| `fromWeek` | **【未确认】/ 不存在**。唯一近似的 `from` 是 `marshal()` 的形参，"起始偏移，最小值为 1，登录态下是日历周"。 |
| `endWeek` | 同上，是 `marshal()` 的形参，不是数据字段。 |
| `step` | **不存在**。EAMS 用 0/1 位串表达任意周次，不需要 `step`。（`step` 那种 `startWeek/step/endWeek` 三元组是**其他教务系统**（如强智/正方）的格式，不要混用。） |

**EAMS 的等价信息全部编码在 `vaildWeeks` 位串里。** 这是平台注释原文：

【源码·EAMS】`HackHeader.js:143-152`

```javascript
/**
 * 对教学周占用串进行缩写表示 marsh a string contain only '0' or '1' which named
 * "vaildWeeks" with length 53
 * 00000000001111111111111111100101010101010101010100000 |
 * |--------------------------------------| (from) (startWeek) (endWeek)
 * from is start position with minimal value 1,in login it's calendar week
 * start startWeek is what's start position you want to mashal based on
 * start,it also has minimal value 1 endWeek is what's end position you want
 * to mashal based on start,it also has minimal value 1
 */
```

---

## 3. `unitCount` 与"一天几大节"

### 3.1 `unitCount` 到底是什么

`unitCount` = **一天里的时间格数量**，即 `table0.activities` 每"天"的长度。`table0.activities` 是一个**扁平的一维数组**，长度 `7 * unitCount`，下标 `星期*unitCount + 节`。

上科大（ShanghaiTech）的两条独立源码给出 `CLASS_NUM = 13`，并明确用 `week*CLASS_NUM + unit` 做索引：

【源码·他校】`Clarivy/CoursePrettier-backend`，`Info.py`：

```python
"""
CLASS_TIME
Begin time of classes
eg. 8:15AM = [8, 15]
"""
CLASS_TIME = [
    [8, 15], [9, 10], [10, 15], [11, 10], [13, 0], [13, 55], [15, 0],
    [15, 55], [16, 50], [18, 0], [18, 55], [19, 50], [20, 45]
]
CLASS_PERIOD = 45          # 一节课 45 分钟
CLASS_NUM = len(CLASS_TIME) # = 13
WEEK_LEN = 7
```

同仓库 `timetable.py:52-59`：

```python
def to_list_index(week_index:int, unit_index: int) -> int:
    return week_index * CLASS_NUM + unit_index
```

【源码·他校】`Course-Table-ICS-Formatter`（`dist.js:511-512`）用硬编码 13：

```javascript
weekday:    Math.floor(i / 13) + 1,   // 0-based → 1-based
startclass: Math.floor(i % 13) + 1,   // 0-based → 1-based
```

> 即：**上科大 `unitCount = 13`（13 个小节/天）**。注意它 13 个时间点两两配对不整齐——说明"是否 2 小节一大节"不是全局常量，要看学校实际作息表。

### 3.2 本校 AHSTU：`unitCount = 12`

【源码·AHSTU】`AHSTUCourseParser.kt:25-41` 的作息表给出 **12 个时间格**：

```kotlin
override fun onParseScheduleTimes(importOption: Int, content: String?) =
    ScheduleTime.listOf(
        8, 0, 8, 45,     // 1
        8, 55, 9, 40,    // 2
        10, 0, 10, 45,   // 3
        10, 55, 11, 40,  // 4

        14, 0, 14, 45,   // 5
        14, 55, 15, 40,  // 6
        16, 0, 16, 45,   // 7
        16, 55, 17, 40,  // 8

        19, 0, 19, 45,   // 9
        19, 55, 20, 40,  // 10
        20, 50, 21, 35,  // 11
        21, 45, 22, 30   // 12
    )
```

`ScheduleTime.listOf(vararg numArr: Int)` 每 4 个整数构造一个时间段（起时、起分、止时、止分），所以这里是 **12 节 × 45 分钟**。

`parseItem()` 里的 `+1` 换算（`groupValues[2].toInt() + 1`）只有在 **0-based 且上界是 11** 时才自洽，即 **`unitCount = 12`**。

**因此：一天 12 小节 = 6 大节**（2 小节一大节），分上午 4、下午 4、晚上 4。

> 对应关系总结：
> - `unitCount = 12` → 一天 12 个**小**节 → **6 大节**
> - 若你的 UI 用"大节"排版，`大的节 = floor(小节下标 / 2) + 1`
> - **`unitCount` 不是"大节数"**，这点务必不要在代码里混淆

⚠️ 但请注意：`unitCount` 是**学校可配置的参数**（上科大 13、本校 12），**不要硬编码**。正确做法是从 `index = N*unitCount+M` 的语句里**反解出 `unitCount` 的实际值**，或直接读 `table0.unitCounts`。

> ⚠️ 关于"`var unitCount = 12;` 这行声明是否存在"：本次**未见到**任何源码出现独立的 `var unitCount = 12;` 声明形式。查到的是 `unitCount` 出现在**表达式**里（`index = 1*unitCount+0;`）以及对象属性 `table0.unitCounts`。是否另有页面级 `var unitCount = N;` 声明，**【未确认】**——建议用 `unitCounts` / 表达式反解双保险。

---

## 4. 学期切换与请求参数

### 4.1 起始页 `courseTableForStd.action`（拿 `ids` / `semester.id` / `tagId`）

一次 GET 就能拿到后续要用的全部"暗号"：

【源码·AHSTU】`AHSTUCourseProvider.kt:30-31,124-132`

```kotlin
private val idsPattern     = "addInput\\(form,\"ids\",\"(\\d+)\"\\)".toRegex()
private val failIdsPattern = "value:\"(\\d+)\"".toRegex()
...
val tp1 = Jsoup.connect("$JWXT_URL/eams/courseTableForStd.action")
    .method(Connection.Method.GET).cookies(cookieMap).execute().body()

val ids = idsPattern.find(tp1)!!.groupValues[1]
val semesterId: String = if (getImportOptFail) {
    failIdsPattern.find(tp1)!!.groupValues[1]   // 兜底：用教务系统里当前已选的学年学期
} else {
    importOptionMap[importOption]["id"].toString()
}
```

- `ids`：形如 `bg.form.addInput(form,"ids","123456");`。**一般有两个，取第一个（学生课表），第二个是班级课表。**一般 6 位数字。【博客】+【源码·他校】
- `semester.id` 兜底：形如 `{empty:"false",value:"203"},"searchTable()"`，取 `value` 的数值。【源码·AHSTU + 源码·他校】

上科大的同一逻辑（更直白地写出了 `tagId` 拼接）：

【源码·他校】`GregTaoo/CoursePrettier`，`IDS/Eams.py:44-75`

```python
@staticmethod
def find_table_id(soup: BeautifulSoup) -> str:
    script_tags = soup.find_all('script')
    for tag in script_tags:
        match = re.search(r'bg.form.addInput\(form,"ids","\d+"\)', tag.text)
        if match:
            return match.group(0).split('"')[-2]
    raise ValueError("Cannot find table id")

async def get_semesters(self):
    text = (await self.get("courseTableForStd.action")).decode("utf-8")
    if text.find('统一身份认证') > 0:
        raise SessionExpiredError()                     # ← 登录态检测！
    mystery_id = text.split('"></div>')[0][-11:]
    default_semester = re.findall(r'\{empty:"false",value:"(\d+)"},"searchTable\(\)"\);', text)[0]
    table_id = self.find_table_id(BeautifulSoup(text, 'html.parser'))
    text = (await self.post('dataQuery.action', {
        'tagId': f'semesterBar{mystery_id}Semester',
        'dataType': 'semesterCalendar',
        'value': 6,
        'empty': False
    })).decode("utf-8")
    matches = re.findall(r'\{id:(\d+),schoolYear:"(\d+-\d+)",name:"(.*?)"}', text)
    ...
```

> **登录态检测的技巧很实用**：响应里含 `统一身份认证` 就说明 session 过期（被重定向到登录页）。

### 4.2 取全部学期列表 `dataQuery.action`

`POST dataQuery.action`，参数：

| 参数 | 值 | 说明 |
|---|---|---|
| `tagId` | `semesterBar{mysteryId}Semester` | `mysteryId` 由首页 HTML 推导（上科大用"`"></div>` 前 11 个字符"的土办法） |
| `dataType` | `semesterCalendar` | 固定 |
| `value` | `6`（或 `123`） | 【源码·他校】两版分别用 6 和 123，含义**【未确认】** |
| `empty` | `false` | 固定 |

返回是**类 JSON 的 JS 字面量**（可被 `eval` / pyjson5 解析），条目形如：

```javascript
{id:203,schoolYear:"2023-2024",name:"2"}
```

> 电子科大的解析器直接 `eval('(' + sourceText + ')').semesters`，说明外层包了一层 `{semesters: [...]}`。【源码·他校】

### 4.3 取课表 `courseTableForStd!courseTable.action`

**注意：本校适配器用的是 GET + query string；电子科大插件也用 GET；但社区博客记录的是 POST。两种都有人用，说明服务端两者都接受。**【源码·AHSTU + 源码·他校 + 博客】

【源码·AHSTU】本校的实际写法（**取不到学期列表时也能用，推荐照抄**）：

```kotlin
Jsoup.connect("$JWXT_URL/eams/courseTableForStd!courseTable.action")
    .method(Connection.Method.GET)
    .cookies(cookieMap)
    .data("setting.kind", "std")     // 学生课表
    .data("semester.id", semesterId)
    .data("ids", ids)
    .execute().body()
```

【源码·他校】电子科大的 URL（多了 `ignoreHead`、`startWeek`、`tutorRedirectstudentId`）：

```
courseTableForStd!courseTable.action?ignoreHead=1&setting.kind=std&startWeek=1&semester.id=203&ids=134775
```

上科大版（`tutorRedirectstudentId` 与 `ids` 同值）：
```python
f"courseTableForStd!courseTable.action?ignoreHead=1&setting.kind=std&startWeek={...}&semester.id={semester_id}&ids={table_id}&tutorRedirectstudentId={table_id}"
```

【博客】（`blog.ch34k.xyz`，电子科大 UESTClife 后端日志）对该接口的 POST 参数说明：

> 请求方式为 POST，参数包括
> - `ignoreHead` = 不知道，默认是 1
> - `setting.kind` = 学生课表 std / 班级课表 class
> - `startWeek` = 第几周
> - `project.id` = 不知道，默认是 1
> - `semester.id` = 学期学年
> - `ids` = 学生课表(142846) / 班级课表(5522)

**参数表汇总：**

| 参数 | 是否必需 | 取值 | 说明 |
|---|---|---|---|
| `setting.kind` | **必需** | `std` / `class` | `std` = 学生课表，`class` = 班级课表 |
| `semester.id` | **必需** | 数字，如 `203` | 学期 ID，来自 §4.1 的 `value` 或 §4.2 列表 |
| `ids` | **必需** | 6 位数字 | 学生 ID，来自 `bg.form.addInput(form,"ids","...")` |
| `ignoreHead` | 可选 | `1` | 含义【未确认】，取 1 即可 |
| `startWeek` | 可选 | 如 `1`，常留空 | 起始显示周 |
| `project.id` | 可选 | `1` | 含义【未确认】 |
| `tutorRedirectstudentId` | 可选（上科大用） | 与 `ids` 同值 | 导师跳转场景 |

### 4.4 关于 `courseTableForStd!index.action`

**【未确认】**。本次查到的**所有**源码都只使用 `courseTableForStd.action` 与 `courseTableForStd!courseTable.action`，没有任何仓库使用 `courseTableForStd!index.action`。

- 若遇到 `!index.action`，很可能是带框架（iframe/`#frmright`）的另一套 EAMS 皮肤入口，**没有源码佐证，请勿依赖**。
- 如果需要"进入课表页先做一次握手"，用 `courseTableForStd.action`（GET）即可，它同时完成 ids 下发。

---

## 5. 从登录到拿到课表：CAS/SSO 完整链路

### 5.1 本校 AHSTU 的真实 SSO 流程（可直接照抄）

【源码·AHSTU】`AHSTUCourseProvider.kt` 全文关键部分：

```kotlin
companion object {
    private const val JWXT_HOST = "jwxt.ahstu.edu.cn"
    private const val SSO_HOST  = "sso.ahstu.edu.cn"
    private const val JWXT_URL  = "http://$JWXT_HOST"
    private const val SSO_URL   = "http://$SSO_HOST"

    // 登录地址：SSO 带 service 参数，登录成功后会 302 回 EAMS
    private const val SSO_LOGIN_URL  = "$SSO_URL/sso/login?service=http://jwxt.ahstu.edu.cn/eams/login.action"
    private const val SSO_LOGOUT_URL = "$SSO_URL/sso/logout?service=http://jwxt.ahstu.edu.cn"
    private const val SSO_CHECK_CODE_URL        = "$SSO_URL/sso/code/code.jsp"          // 验证码图片
    private const val SSO_CHECK_CODE_VERIFY_URL = "$SSO_URL/sso/code/validationCode.jsp" // 校验验证码
}

override val enableCaptcha = true   // ← 本校登录需要验证码！

// 1) GET 登录页，拿 cookie
override suspend fun onLoadLoginPage(importOption: Int): LoginPageInfo {
    cookieMap = Jsoup.connect(SSO_LOGIN_URL).method(Connection.Method.GET).execute().cookies()
    return LoginPageInfo(SSO_CHECK_CODE_URL)
}

// 2) 预校验验证码（可选但很实用，避免带着错验证码去登录）
override suspend fun onLogin(...) {
    if (captchaCode == null || captchaCode.length != 4) CourseAdapterException.Error.CAPTCHA_CODE_ERROR.report()

    val verifyCodeResTp: String = Jsoup.connect("$SSO_CHECK_CODE_VERIFY_URL?code=$captchaCode")
        .cookies(cookieMap).execute().body()
    val verifyCodeRes = JSONObject(verifyCodeResTp)
    if (!verifyCodeRes.getBoolean("success")) CourseAdapterException.Error.CAPTCHA_CODE_ERROR.report()

    // 3) 密码先 base64，再 POST 到 SSO
    val passwordB64 = Base64.encodeToString(userPw.toByteArray(), Base64.NO_WRAP)
    val loginRes = Jsoup.connect(SSO_LOGIN_URL)
        .method(Connection.Method.POST)
        .cookies(cookieMap)
        .data("username", userId)
        .data("password", passwordB64)
        .data("code", captchaCode)
        .data("lt", "e1s1")            // 看起来是固定值
        .data("_eventId", "submit")
        .followRedirects(false)        // ← 关键：自己接管 302
        .execute()

    if (!loginRes.hasHeader("Location")) CourseAdapterException.Error.LOGIN_SERVER_ERROR.report(msg = "登录失败了")
    val loginUrl = loginRes.header("Location") ?: EMPTY

    // 4) 跟随 SSO 给的 Location 去换 EAMS 的 session cookie！
    cookieMap = Jsoup.connect(loginUrl)
        .method(Connection.Method.GET)
        .followRedirects(false)
        .ignoreHttpErrors(true)        // 这一跳可能返回 4xx，忽略错误码
        .execute()
        .cookies()
}
```

**要点提炼（本校）：**

| 步骤 | 方法与 URL | 产出 |
|---|---|---|
| 1 | `GET http://sso.ahstu.edu.cn/sso/login?service=http://jwxt.ahstu.edu.cn/eams/login.action` | SSO cookie（cookieMap） |
| 2 | `GET http://sso.ahstu.edu.cn/sso/code/code.jsp` | 验证码图片（4 位） |
| 3 | `GET .../sso/code/validationCode.jsp?code=XXXX` | `{"success":true/false}` |
| 4 | `POST` 同一登录 URL，表单 `username` / `password`(**Base64**) / `code` / `lt=e1s1` / `_eventId=submit`，**不自动跳转** | `Location` 响应头 |
| 5 | `GET <Location>`，**不自动跳转**、忽略 HTTP 错误码 | **EAMS 的 session cookie** |
| 6 | `GET http://jwxt.ahstu.edu.cn/eams/courseTableForStd.action` | `ids`、`semester.id`、`tagId` |
| 7 | `GET .../courseTableForStd!courseTable.action?setting.kind=std&semester.id=..&ids=..` | 课表 JS |
| 8 | 登出：`GET http://sso.ahstu.edu.cn/sso/logout?service=http://jwxt.ahstu.edu.cn` | 清 cookie |

> **本校登录是"ticket 式"而不是"标准 CAS `?ticket=ST-...`"**：SSO 直接 302 到 `eams/login.action`，由 EAMS 侧完成票证校验并下发自己的 cookie。
> **表单字段名 `lt` / `_eventId` / `code` 是 CAS 系产品的常见字段**，但**本校的验证码是额外一层**（`sso/code/*`），标准 CAS 没有这个。**这说明本校 SSO 是深度定制的**，不要照搬其他学校的 CAS 代码。

### 5.2 对照：标准 CAS + EAMS 的通用流程（电子科大【博客】）

`blog.ch34k.xyz` 的抓包记录，说明"通用 CAS"长什么样：

```
1. 请求 http://eams.uestc.edu.cn/eams/home!submenus.action
      → 获得 cookie: sto-id-20480
2. 302 跳转 http://idas.uestc.edu.cn/authserver/login?service=http%3A%2F%2Feams.uestc.edu.cn%2Feams%2Fhome%21submenus.action
3. 提交 idas 的 cookie，登录 idas
      → 获得 cookie: JSESSIONID_ids1（建议入库）
4. 302 跳转 http://eams.uestc.edu.cn/eams/home!submenus.action?ticket=xxxxx
      （ticket 用于验证，跳转速度一定要快，否则 500）
5. 跳转 http://eams.uestc.edu.cn/eams/home!submenus.action;jsessionid=xxxxx
6. 200 + 获得 cookie: JSESSIONID   ← 这就是 EAMS 的 session
```

同篇还记录了 **CAS 验证码**接口（很值得参考，因为也是定制）：

| 用途 | URL | 说明 |
|---|---|---|
| 是否需要验证码 | `.../authserver/needCaptcha.html?username=<学号>&_=<毫秒时间戳>` | 返回 `true\n` / `false\n` |
| 验证码图片 | `.../authserver/captcha.html` | 点"换一张"时加 `ts` 参数 |

以及 EAMS 登录后**实际起作用的 cookie**：

> 服务器有个三级域的 cookie 是 `iPlanetDirectoryPro`。…… 实际上主要起作用的 cookie 就是 `CASTGC`，即使只有这一个，依然是登录状态。

### 5.3 Session / Cookie 名字汇总

| Cookie | 出现位置 | 作用 | 证据 |
|---|---|---|---|
| **`JSESSIONID`** | EAMS 域（`jwxt.ahstu.edu.cn`） | **EAMS session，最关键的** | 【博客】+【源码·他校】 |
| `iPlanetDirectoryPro` | 父域 | CAS 跨站票证 | 【博客】 |
| `CASTGC` | CAS 域（`authserver`） | CAS 主票据；单独存在也能算已登录 | 【博客】 |
| `JSESSIONID_ids1` | CAS 域 | CAS 的服务端 session | 【博客】 |
| `sto-id-20480` | EAMS 域 | 反爬/负载均衡 cookie | 【博客】 |
| `semester.id` | EAMS 域 | **就存在 cookie 里**，值 = 当前默认学期 ID | 【博客】 |
| `LOGIN_SESSION` / `STUDENT_ID` | — | **上科大 CoursePrettier 自己的** Application cookie（存 pickle 化的 cookieJar），**不是 EAMS 的** | 【源码·他校】 |

> ⚠️ **本校的专门提示**：`sso.ahstu.edu.cn` 与 `jwxt.ahstu.edu.cn` 是**两个不同域**，但**都是 `http://` 而非 `https://`**（源码里就写的 `http://`）。
> 在 Android 上这会被 **cleartext traffic 策略**拦截，必须在 `AndroidManifest.xml` 的 `<application>` 或 `network_security_config.xml` 里为本域放行明文 HTTP。**这是本项目一个必须处理的工程点**（此条为【推断】+【源码·AHSTU】指明的协议事实）。

---

## 6. 推荐的开源仓库（按对本项目价值排序）

| # | 仓库 | 语言 / 星数 | 提供的信息 | 价值 |
|---|---|---|---|---|
| 1 | **[XFY9326/Schedule](https://github.com/XFY9326/Schedule)**（PureSchedule） | Kotlin / ~12★ | **安徽科技学院本校适配器**：`AHSTUCourseProvider.kt`（完整 SSO + 验证码 + ids 抓取）、`AHSTUCourseParser.kt`（正则 + 12 节作息表 + 周次位串解析）、`AHSTUImportConfig.kt` | ⭐⭐⭐⭐⭐ **唯一直接对口本校的开源实现**，且是 Kotlin/Android，可直接参考代码结构 |
| 2 | **[GregTaoo/CoursePrettier](https://github.com/GregTaoo/CoursePrettier)** | Python / 5★ | 完整 EAMS `Eams.py`（`find_table_id`、`get_semesters`、`get_course_table` 正则）、`ICSGenerator.js` 确认 `weeks[1]` = 第 1 周 | ⭐⭐⭐⭐ 正则写法最完整，周次下标语义在此得到交叉验证 |
| 3 | **[Clarivy/CoursePrettier-backend](https://github.com/Clarivy/CoursePrettier-backend)** | Python / 6★ | **`HackHeader.js` 内联了 EAMS 官方 JS**（`TaskActivity` / `CourseTable` / `marshal` 全部原始定义）、`HackFooter.js` 导出 `table0.activities`、`Info.py` 给出 `CLASS_NUM=13` | ⭐⭐⭐⭐ **`TaskActivity` 11 参数定义的唯一权威来源** |
| 4 | **[Yidadaa/UESTC_Helper](https://github.com/Yidadaa/UESTC_Helper)** | JavaScript / — | `parser.js`：`info[3]`=教师、`info[7]`=课程名(含ID)、`info[11]`=教室、`info[13]`=周次串；`services.js` 给出全部 URL；`docs/旧版插件逻辑说明.md` 有完整 URL 对照表 | ⭐⭐⭐⭐ 交叉验证"教师 vs 课程"位置的最佳样例；日志式文档信息密度极高 |
| 5 | **[SupremeLiam/Course-Table-ICS-Formatter](https://github.com/SupremeLiam/Course-Table-ICS-Formatter)**（原 eastpiger/wtlyu） | JavaScript / — | `dist.js`：`table0.activities[i]` 扁平化处理、`Math.floor(i/13)+1` / `i%13+1` 的周-节换算、连堂合并算法 | ⭐⭐⭐ 浏览器端"一键导出"的最简参考实现 |
| 6 | [Clarivy/CoursePrettier-frontend](https://github.com/Clarivy/CoursePrettier-frontend) | TypeScript / 5★ | 后端 API 的前端消费方式；`getTermBegin` 取学期起始日 | ⭐⭐ 辅助参考 |

**另外两个值得一读的非 GitHub 资料：**

- [清水时光小程序后端开发日志](https://blog.ch34k.xyz/2019/01/27/%E6%B8%85%E6%B0%B4%E6%97%B6%E5%85%89%E5%B0%8F%E7%A8%8B%E5%BA%8F%E5%90%8E%E7%AB%AF%E5%BC%80%E5%8F%91%E6%97%A5%E5%BF%97/) — EAMS 抓包最详尽的公开笔记（CAS 链路、cookie 名、全部 POST 参数）。
- [Introduce to CoursePrettier](https://clarivy.github.io/posts/courseprettier/courseprettier/) — 说明 EAMS 课表为什么难解析、CORS 限制与后端代理方案。

> 关于你提到的 **"WakeUp 课程表导入"** 与 **"Rimo/CourseTable"**：
> - WakeUp 的教务导入是**闭源商业 App**，导入解析逻辑不在开源仓库中，本次**未找到**可读源码 → **【未确认】**。
> - **`RimoChan` 名下没有 `CourseTable` 仓库**（已核对其全部仓库列表，只有 `stable-diffusion-anime-tag-benchmark` 等无关项目）→ **【未确认】**，很可能是记混了。易混淆的真实项目是 [mainxml/CourseTable](https://github.com/mainxml/CourseTable)（Android 课程表，与 EAMS 无关）。
> - **小爱课程表**的解析器确实有大量开源仓库（如 `imshixin/AiSchedule`、`Surine/edu_parser`），但**均未覆盖 EAMS**，且它们的 `parser` 面向其自有 JSON schema，对本项目的**格式**没有参考价值。

---

## 7. 推荐解析策略

### 7.1 目标数据结构

```
ScheduleSemester
├── semesterId : String          // "203"
├── semesterName : String        // "2023-2024 学年 第 2 学期"（由 schoolYear + name 拼）
├── unitCount : Int              // 12（一天小节数，从数据反解，勿硬编码）
└── courses : List<Course>

Course                             // 下列"参数N"均按 §2.3 的 0-based 下标
├── courseId   : String          // TaskActivity args[2] = courseId
├── courseName : String          // TaskActivity args[3] = courseName，需 strip 掉尾部 "(...)" 后缀
├── teacherName: String          // 优先从 var teachers=[{name:"..."}] 取，回退 args[1] = teacherName
├── roomName   : String          // TaskActivity args[5] = roomName
├── remark     : String?         // TaskActivity args[8] = remark
└── slots      : List<Slot>      // 每条 index 赋值一条；相邻 index 合并成连堂

Slot
├── dayOfWeek  : Int             // 1..7 （周一=1）
├── startUnit  : Int             // 1..unitCount
├── endUnit    : Int             // 含端点；单节时 == startUnit
└── weeks      : IntArray        // 实际生效的周次列表，如 [1..16]
```

### 7.2 伪代码

```
fun parseEamsTable(html: String): ScheduleSemester {

    // ---------- 0) 只取课表脚本，避开页面噪音 ----------
    // 本校验证过的选择器；取不到再退回"取最后一个 <script>"
    val js = dom(html).selectFirst("div#ExportA > script")?.html()
          ?: dom(html).select("script").lastOrNull()?.html()
          ?: error("EAMS: 未找到课表脚本，可能是 session 过期")

    // 登录态检测（上科大验证过的手法）
    if (html.contains("统一身份认证")) error("EAMS: session 过期，需重新登录")

    // ---------- 1) 反解 unitCount（勿硬编码 12/13） ----------
    // 首选：读 table0 构造函数实参  new CourseTable(2024, 12, "std")
    // 回退：从 "index = 3*unitCount+0;" 的节位数上界推 unitCount
    //       （星期上界恒为 6，推不出 unitCount，必须用节位数：max(group2)+1 <= unitCount）
    val unitCount = parseCourseTableCtorArgs(js)?.second      // "12"
        ?: Regex("""index\s*=\s*(\d+)\s*\*\s*unitCounts?\s*\+\s*(\d+)""")
             .findAll(js)
             .maxOfOrNull { it.groupValues[2].toInt() + 1 }   // 节数下界，足够定位 12 节作息表
        ?: error("EAMS: 无法确定 unitCount")

    // ---------- 2) 按 "var teachers = [...]" 切分课程块 ----------
    // 每个块 = 一门课（或其一个教学班）。块内包含 TaskActivity(...) 和若干 index 赋值
    val blocks = splitByScriptTag(js, Regex("""var\s*teachers\s*=\s*\[.*?\];"""))

    val courses = mutableListOf<Course>()
    for (block in blocks) {

        // ---------- 3) TaskActivity 参数（按 §2.3 平台定义的语义位置取值） ----------
        val args = parseTaskActivityArgs(block)   // 切成 11 个字符串实参（先处理转义引号！）
        //  args[0]=teacherId  args[1]=teacherName args[2]=courseId  args[3]=courseName
        //  args[4]=roomId     args[5]=roomName     args[6]=vaildWeeks  args[7]=taskId …

        // 教师：优先 teachers 数组，回退 argument 1
        val teacher = Regex("""name:"([^"]+)"""")
            .findAll(blockTeachersPart(block))
            .joinToString(",") { it.groupValues[1] }
            .ifEmpty { args[1] }

        // 课程名：去掉尾部括号后缀（UESTC + 上科大双重佐证）
        val name = stripTrailingParenSuffix(args[3])     // "高等数学(1)" -> "高等数学"

        // ---------- 4) 周次位串 -> 周次列表（下标 0 是填充位！） ----------
        val weeks = parseWeeks(args[6])

        // ---------- 5) index 赋值 -> 节次槽位，合并连堂 ----------
        val rawSlots = mutableListOf<Pair<Int, Int>>()   // (day0based, unit0based)
        for (m in Regex("""index\s*=\s*(\d+)\s*\*\s*unitCounts?\s*\+\s*(\d+)""").findAll(block)) {
            val day  = m.groupValues[1].toInt()           // 0 = 周一
            val unit = m.groupValues[2].toInt()           // 0 = 第1节
            rawSlots += day to unit
        }
        val slots = mergeConsecutive(rawSlots).map { (day, u0, u1) ->
            Slot(dayOfWeek = day + 1, startUnit = u0 + 1, endUnit = u1 + 1, weeks = weeks)
        }

        courses += Course(args[2], name, teacher, args[5], args[8], slots)
    }

    return ScheduleSemester(/* … */)
}


// ---------- 周次解析：唯一重要的一条 ----------
fun parseWeeks(s: String): IntArray {
    // EAMS 原文注释："53个0/1组成的字符串，代表了一年的53周"
    // 本校 PureSchedule 的实现：跳 0 号位，str[i+1] 对应第 i+1 周
    val out = mutableListOf<Int>()
    for (i in 0 until s.length - 1) {
        if (s[i + 1] == '1') out += (i + 1)      // ← 下标 1 = 第 1 周
    }
    return out.toIntArray()
    // 等价交叉验证（CoursePrettier-frontend）: weeks[i]=='1' 时取周 i，i 从 1 开始
}


// ---------- 连堂合并 ----------
fun mergeConsecutive(list: List<Pair<Int,Int>>): List<Triple<Int,Int,Int>> {
    // 同一天、unit 连续 -> 合成一个 (day, startUnit, endUnit)
}
```

### 7.3 解析时必须注意的 7 个坑

1. **先处理转义引号**。课表 JS 可能是"字符串里套 JS"，参数两边是 `\"`。UESTC 的做法是 `JSON.stringify(sourceText)` 后 `split('\\"')`；上科大是直接对源串跑正则。**两种都要能兜住**。
2. **不要数"第 3 个参数"**，用语义锚点：教师从 `teachers` 数组取，课程名用"带括号的那个参数"或 EAMS 的 11 参数定义定位。
3. **课程名去括号后缀**。`"高等数学(1)"` → `"高等数学"`。上科大正则**强制要求**括号存在，说明这是常态。
4. **`vaildWeeks` 注意拼写**（不是 `validWeeks`），下标 0 是填充位，**下标 1 = 第 1 周**。改错一位会让整个学期错一周。
5. **`unitCount` 别硬编码**。本校 12、上科大 13，是学校配置项。优先反解，其次 `table0.unitCounts`。
6. **`activities` 是扁平数组**，长度 `7*unitCount`，同一格可能有多门课叠放（数组元素是列表），需要逐格遍历而不是"按课程分组后假设一个时间"。
7. **本校是 `http://`**，Android 必须放行 cleartext，否则请求直接失败而不是报格式错误——别把网络问题误判成解析问题。

### 7.4 尚未确认、建议用真实样本收口的两件事

拿到一份**真实的 AHSTU 课表页样本**后，请优先确认：

1. 页面里是否真有独立的 `var unitCount = 12;` 声明，还是只有 `table0.unitCounts = 12` 与 `N*unitCount+M` 表达式 → 决定 §7.2 步骤 1 的取法。
2. EAMS 版本是否仍是 **11 参数**？若本校是"简化版" `TaskActivity(teacherName, courseName, roomId, roomName, ...)`（即少了前置的 `teacherId`/`courseId`），则映射要改成 `teacher=args[0]`、`courseName=args[1]`、`roomName=args[3]` → 决定 §7.2 步骤 3 的位置表。
   判别方法：数实参个数（11 vs 更少），或看第 1 个实参是否为纯数字 ID。

这两点**只要看一份样本就能定案**，而且一旦把参数表写成**一张可切换的常量表**，后续改版也只需改这一处。