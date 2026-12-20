module ops(
    input [7:0] a, input [7:0] b, input [2:0] s,
    output [8:0] add, output [8:0] sub, output [15:0] mul,
    output [7:0] div, output [7:0] mod, output [7:0] sdiv, output [7:0] smod,
    output [7:0] bits, output [5:0] red, output [5:0] cmp, output [3:0] scmp,
    output [15:0] shl, output [7:0] shr, output [7:0] sar, output [7:0] sel,
    output idx, output reg [7:0] pm);
    wire signed [7:0] sa = a, sb = b;
    assign add = a + b;
    assign sub = sa - sb;
    assign mul = sa * sb;
    assign div = b == 0 ? 8'd0 : a / b;
    assign mod = b == 0 ? 8'd0 : a % b;
    assign sdiv = b == 0 ? 8'sd0 : sa / sb;
    assign smod = b == 0 ? 8'sd0 : sa % sb;
    assign bits = (a & b) ^ (~a | {b[3:0], b[7:4]});
    assign red = {&a, |a, ^a, ~^a, !a, a && b};
    assign cmp = {a == b, a != b, a < b, a <= b, a > b, a >= b};
    assign scmp = {sa < sb, sa <= sb, sa > sb, sa >= sb};
    assign shl = {8'd0, a} << s;
    assign shr = a >> s;
    assign sar = sa >>> s;
    assign sel = s[0] ? a : b;
    assign idx = a[s];
    always @* begin
        case (s)
            3'd0: pm = a;
            3'd1: pm = b;
            3'd2: pm = -a;
            3'd5: pm = a + 8'd1;
            default: pm = 8'h5a;
        endcase
    end
endmodule
