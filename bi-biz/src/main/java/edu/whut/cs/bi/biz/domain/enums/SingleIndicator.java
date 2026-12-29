package edu.whut.cs.bi.biz.domain.enums;

/**
 * 单项控制指标（JTG/T 5230—2026 第 3.4.5 条，共 16 项）。
 *
 * <p>名称摘自正式标准原文；任一指标命中，全桥技术状况等级直接定为 5 类。</p>
 */
public enum SingleIndicator {

    // 名称逐字取自 JTG/T 5230—2026 正式稿 3.4.5 条（第 11 页），勿随意缩写
    I01(1, "落梁或梁板断裂"),
    I02(2, "主梁控制截面全截面开裂"),
    I03(3, "组合结构主梁结合面贯通开裂，组合作用失效"),
    I04(4, "主梁明显永久变形，变形大于规范值并伴随严重开裂"),
    I05(5, "主拱圈严重变形"),
    I06(6, "圬工拱桥主拱圈砌体大范围断裂、脱落"),
    I07(7, "拱桥拱脚固结失效、明显变位"),
    I08(8, "拱桥腹拱圈、桥面板塌陷或断裂"),
    I09(9, "主要构件混凝土压溃或杆件有失稳趋势"),
    I10(10, "上部结构主要构件严重异常位移，有失稳或落梁趋势"),
    I11(11, "主缆、拉吊索、系杆索严重锈蚀或断裂"),
    I12(12, "桥墩、桥台严重倾斜"),
    I13(13, "扩大基础冲刷超过基底面，冲空面积大于20%"),
    I14(14, "桩柱连接钢筋失效或桩柱严重错位"),
    I15(15, "桩基础核心混凝土大范围缺失"),
    I16(16, "桥台基础、锚碇明显位移、下沉、倾斜");

    private final int no;
    private final String name;

    SingleIndicator(int no, String name) {
        this.no = no;
        this.name = name;
    }

    public int getNo() {
        return no;
    }

    public String getName() {
        return name;
    }

    /**
     * 按序号 1~16 查找枚举。
     *
     * @param no 指标序号
     * @return 对应枚举项
     * @throws IllegalArgumentException 序号超出 1~16
     */
    public static SingleIndicator valueOfNo(int no) {
        for (SingleIndicator indicator : values()) {
            if (indicator.no == no) {
                return indicator;
            }
        }
        throw new IllegalArgumentException("无效的单项控制指标序号: " + no);
    }
}
