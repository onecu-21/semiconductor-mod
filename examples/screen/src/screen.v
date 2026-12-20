// A moving color gradient on a 32x32 display.
// screen = {we, y[4:0], x[4:0], r[7:0], g[7:0], b[7:0]}
module screen(input clk, output [34:0] screen);
    reg [9:0] at = 0;       // the pixel being drawn: {y, x}
    reg [21:0] time_ = 0;
    always @(posedge clk) begin
        at <= at + 10'd1;
        time_ <= time_ + 22'd1;
    end
    wire [4:0] x = at[4:0], y = at[9:5];
    wire [7:0] shift = time_[21:14];
    wire [7:0] r = {x, 3'd0} + shift;
    wire [7:0] g = {y, 3'd0};
    wire [7:0] b = ~r;
    assign screen = {1'b1, y, x, r, g, b};
endmodule
