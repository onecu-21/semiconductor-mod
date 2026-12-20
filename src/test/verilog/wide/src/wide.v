// Paints a 64x64 gradient through the 41-bit display port.
// screen = {we, y[7:0], x[7:0], r[7:0], g[7:0], b[7:0]}
module wide(input clk, output [40:0] screen);
    reg [11:0] at = 0;
    always @(posedge clk) at <= at + 12'd1;
    wire [7:0] x = {2'd0, at[5:0]}, y = {2'd0, at[11:6]};
    assign screen = {1'b1, y, x, x, y, 8'd7};
endmodule
